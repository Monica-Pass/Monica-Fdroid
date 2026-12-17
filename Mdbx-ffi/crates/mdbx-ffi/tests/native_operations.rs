use mdbx_ffi::*;
use std::sync::{Arc, Barrier};
use uuid::Uuid;

struct Fixture {
    dir: tempfile::TempDir,
    vault: Arc<MdbxVault>,
    collection: String,
    object: String,
}

impl Fixture {
    fn new() -> Self {
        let dir = tempfile::tempdir().unwrap();
        let path = dir
            .path()
            .join("native.mdbx")
            .to_string_lossy()
            .into_owned();
        let vault = create_vault_with_tiga_mode(
            path,
            "synthetic-native".into(),
            "first".into(),
            MdbxTigaMode::Sky,
        )
        .unwrap();
        let collection = Uuid::new_v4().to_string();
        let object = Uuid::new_v4().to_string();
        vault
            .execute_write_operation(
                Uuid::new_v4().to_string(),
                "fixture".into(),
                vec![
                    MdbxWriteCommand::CreateProject {
                        project_id: collection.clone(),
                        title: "fixture".into(),
                    },
                    MdbxWriteCommand::CreateEntry {
                        entry_id: object.clone(),
                        project_id: collection.clone(),
                        entry_type: "com.example.native".into(),
                        title: "before".into(),
                        payload_json: "{}".into(),
                    },
                ],
            )
            .unwrap();
        Self {
            dir,
            vault,
            collection,
            object,
        }
    }

    fn open(&self) -> Arc<MdbxVault> {
        open_vault(
            self.dir
                .path()
                .join("native.mdbx")
                .to_string_lossy()
                .into_owned(),
            "synthetic-native".into(),
            "second".into(),
        )
        .unwrap()
    }

    fn update(&self, title: &str) -> MdbxWriteCommand {
        MdbxWriteCommand::UpdateEntry {
            entry_id: self.object.clone(),
            project_id: self.collection.clone(),
            entry_type: "com.example.native".into(),
            title: title.into(),
            payload_json:
                r#"{"precise":900719925474099312345,"nested":{"future":null},"array":[1,null,""]}"#
                    .into(),
        }
    }

    fn attachment(&self, id: &str) -> MdbxAttachmentBatchCommand {
        MdbxAttachmentBatchCommand::Create {
            attachment_id: id.into(),
            project_id: self.collection.clone(),
            entry_id: Some(self.object.clone()),
            file_name: "synthetic.txt".into(),
            media_type: None,
            content: b"synthetic attachment".to_vec(),
        }
    }
}

fn write(
    vault: &MdbxVault,
    revision: MdbxVaultRevision,
    id: &str,
    commands: Vec<MdbxWriteCommand>,
    attachments: Vec<MdbxAttachmentBatchCommand>,
) -> Result<MdbxNativeWriteResult, MdbxFfiError> {
    let branch = revision
        .branches
        .iter()
        .find(|b| b.branch_name == "main")
        .unwrap()
        .branch_id
        .clone();
    vault.execute_guarded_native_operation(
        revision,
        branch,
        id.into(),
        "native-fixture".into(),
        commands,
        attachments,
        default_composite_write_operation_limits(),
    )
}

#[test]
fn future_schema_object_and_attachment_share_one_recoverable_commit() {
    let f = Fixture::new();
    let object = Uuid::new_v4().to_string();
    let attachment = Uuid::new_v4().to_string();
    let operation = Uuid::new_v4().to_string();
    let command = MdbxWriteCommand::CreateObject {
        object_id: object.clone(),
        collection_id: f.collection.clone(),
        object_type_id: "com.example.future".into(),
        title: "future".into(),
        payload_json: r#"{"number":900719925474099312345,"unknown":[null,""]}"#.into(),
        payload_schema_version: 17,
    };
    let content = MdbxAttachmentBatchCommand::Create {
        attachment_id: attachment.clone(),
        project_id: f.collection.clone(),
        entry_id: Some(object.clone()),
        file_name: "future.bin".into(),
        media_type: None,
        content: b"future content".to_vec(),
    };
    let revision = f.vault.get_vault_revision().unwrap();
    let count = f.vault.list_commit_history(100, None).unwrap().items.len();
    // An invalid owner after object creation must roll back the entire operation.
    let invalid = MdbxAttachmentBatchCommand::Create {
        attachment_id: Uuid::new_v4().to_string(),
        project_id: f.collection.clone(),
        entry_id: Some(Uuid::new_v4().to_string()),
        file_name: "invalid.bin".into(),
        media_type: None,
        content: vec![1],
    };
    assert!(write(
        &f.vault,
        revision.clone(),
        &Uuid::new_v4().to_string(),
        vec![command.clone()],
        vec![invalid]
    )
    .is_err());
    assert!(f
        .vault
        .get_object_summary(object.clone())
        .unwrap()
        .is_none());
    assert_eq!(
        count,
        f.vault.list_commit_history(100, None).unwrap().items.len()
    );
    let saved = write(
        &f.vault,
        revision.clone(),
        &operation,
        vec![command.clone()],
        vec![content.clone()],
    )
    .unwrap();
    let reopened = f.open();
    assert_eq!(
        count + 1,
        reopened.list_commit_history(100, None).unwrap().items.len()
    );
    let summary = reopened.get_object_summary(object).unwrap().unwrap();
    assert_eq!(17, summary.payload_schema_version);
    assert_eq!(saved.operation.commit_id, summary.head_commit_id);
    assert_eq!(
        b"future content",
        reopened
            .read_attachment_content(attachment, 1024)
            .unwrap()
            .as_slice()
    );
    assert!(
        write(
            &reopened,
            revision,
            &operation,
            vec![command],
            vec![content]
        )
        .unwrap()
        .operation
        .already_committed
    );
    assert_eq!(
        count + 1,
        reopened.list_commit_history(100, None).unwrap().items.len()
    );
}

#[test]
fn native_combined_commit_reopens_and_retries_without_repeating_or_disclosing() {
    let f = Fixture::new();
    let revision = f.vault.get_vault_revision().unwrap();
    let id = Uuid::new_v4().to_string();
    let attachment = Uuid::new_v4().to_string();
    let count = f.vault.list_commit_history(100, None).unwrap().items.len();
    let saved = write(
        &f.vault,
        revision.clone(),
        &id,
        vec![f.update("saved")],
        vec![f.attachment(&attachment)],
    )
    .unwrap();
    assert!(!saved.operation.already_committed);
    assert_eq!(saved.attachment_ids, vec![attachment.clone()]);
    assert_eq!(
        f.vault.list_commit_history(100, None).unwrap().items.len(),
        count + 1
    );
    assert_eq!(
        f.vault
            .get_object_summary(f.object.clone())
            .unwrap()
            .unwrap()
            .head_commit_id,
        saved.operation.commit_id
    );
    let reopened = f.open();
    let receipt = reopened.get_operation_receipt(id.clone()).unwrap().unwrap();
    assert_eq!(receipt.item.commit_id, saved.operation.commit_id);
    assert_eq!(receipt.item.changes.len(), 2);
    assert_eq!(
        reopened
            .read_attachment_content(attachment.clone(), 1024)
            .unwrap(),
        b"synthetic attachment"
    );
    // A later edit must survive recovery of the earlier, already committed operation.
    write(
        &reopened,
        reopened.get_vault_revision().unwrap(),
        &Uuid::new_v4().to_string(),
        vec![f.update("later")],
        vec![],
    )
    .unwrap();
    let retry = write(
        &reopened,
        revision.clone(),
        &id,
        vec![f.update("saved")],
        vec![f.attachment(&attachment)],
    )
    .unwrap();
    assert!(retry.operation.already_committed);
    assert_eq!(retry.operation.commit_id, saved.operation.commit_id);
    assert_eq!(
        reopened
            .get_object_summary(f.object.clone())
            .unwrap()
            .unwrap()
            .title,
        "later"
    );
    assert!(write(
        &reopened,
        revision,
        &id,
        vec![f.update("different intent")],
        vec![f.attachment(&attachment)]
    )
    .is_err());
}

#[test]
fn failed_attachment_rolls_back_objects_receipt_history_and_frontier() {
    let f = Fixture::new();
    let revision = f.vault.get_vault_revision().unwrap();
    let id = Uuid::new_v4().to_string();
    let attachment = Uuid::new_v4().to_string();
    let result = write(
        &f.vault,
        revision.clone(),
        &id,
        vec![f.update("must rollback")],
        vec![
            f.attachment(&attachment),
            MdbxAttachmentBatchCommand::Delete {
                attachment_id: Uuid::new_v4().to_string(),
            },
        ],
    );
    assert!(result.is_err());
    assert!(f.vault.get_operation_receipt(id).unwrap().is_none());
    assert_eq!(
        f.vault.get_vault_revision().unwrap().branches[0].head_commit_id,
        revision.branches[0].head_commit_id
    );
    assert_eq!(
        f.vault
            .get_object_summary(f.object.clone())
            .unwrap()
            .unwrap()
            .title,
        "before"
    );
    assert!(f.vault.read_attachment_content(attachment, 1024).is_err());
}

#[test]
fn move_keeps_attachment_identity_and_rolls_back_with_the_entry() {
    let f = Fixture::new();
    let attachment = Uuid::new_v4().to_string();
    write(
        &f.vault,
        f.vault.get_vault_revision().unwrap(),
        &Uuid::new_v4().to_string(),
        vec![],
        vec![f.attachment(&attachment)],
    )
    .unwrap();
    let target = Uuid::new_v4().to_string();
    let revision = f.vault.get_vault_revision().unwrap();
    let commands = vec![
        MdbxWriteCommand::CreateProject {
            project_id: target.clone(),
            title: "destination".into(),
        },
        MdbxWriteCommand::MoveEntry {
            entry_id: f.object.clone(),
            project_id: f.collection.clone(),
            target_project_id: target.clone(),
        },
    ];
    let failed = write(
        &f.vault,
        revision.clone(),
        &Uuid::new_v4().to_string(),
        commands.clone(),
        vec![MdbxAttachmentBatchCommand::Delete {
            attachment_id: Uuid::new_v4().to_string(),
        }],
    );
    assert!(failed.is_err());
    assert_eq!(
        f.vault
            .get_object_summary(f.object.clone())
            .unwrap()
            .unwrap()
            .collection_id,
        f.collection
    );
    assert_eq!(
        f.vault
            .get_attachment(attachment.clone())
            .unwrap()
            .unwrap()
            .project_id,
        f.collection
    );
    assert!(f
        .vault
        .get_collection_summary(target.clone())
        .unwrap()
        .is_none());
    let saved = write(
        &f.vault,
        revision,
        &Uuid::new_v4().to_string(),
        commands,
        vec![],
    )
    .unwrap();
    let moved = f.vault.get_attachment(attachment.clone()).unwrap().unwrap();
    assert_eq!(moved.project_id, target);
    let history = f.vault.list_commit_history(100, None).unwrap();
    let commit = history
        .items
        .iter()
        .find(|c| c.commit_id == saved.operation.commit_id)
        .unwrap();
    assert!(commit.changes.iter().any(|c| c.object_id == attachment));
    assert!(commit.changes.iter().any(|c| c.object_id == f.object));
    assert_eq!(
        f.vault
            .read_attachment_content(attachment.clone(), 1024)
            .unwrap(),
        b"synthetic attachment"
    );
    let reopened = f.open();
    assert_eq!(
        reopened
            .get_attachment(attachment)
            .unwrap()
            .unwrap()
            .project_id,
        target
    );
}

#[test]
fn stale_attachment_only_write_is_rejected_and_same_receipt_can_be_replayed() {
    let f = Fixture::new();
    let revision = f.vault.get_vault_revision().unwrap();
    let id = Uuid::new_v4().to_string();
    let attachment = Uuid::new_v4().to_string();
    let saved = write(
        &f.vault,
        revision.clone(),
        &id,
        vec![],
        vec![f.attachment(&attachment)],
    )
    .unwrap();
    let retry = write(
        &f.vault,
        revision.clone(),
        &id,
        vec![],
        vec![f.attachment(&attachment)],
    )
    .unwrap();
    assert_eq!(retry.operation.commit_id, saved.operation.commit_id);
    assert!(retry.operation.already_committed);
    assert!(matches!(
        write(
            &f.vault,
            revision,
            &Uuid::new_v4().to_string(),
            vec![],
            vec![MdbxAttachmentBatchCommand::Delete {
                attachment_id: attachment.clone()
            },]
        ),
        Err(MdbxFfiError::RevisionConflict)
    ));
    assert_eq!(
        f.vault.read_attachment_content(attachment, 1024).unwrap(),
        b"synthetic attachment"
    );
}

#[test]
fn independent_connections_with_same_frontier_allow_exactly_one_combined_commit() {
    let f = Fixture::new();
    let revision = f.vault.get_vault_revision().unwrap();
    let barrier = Arc::new(Barrier::new(2));
    let jobs: Vec<_> = [f.vault.clone(), f.open()]
        .into_iter()
        .enumerate()
        .map(|(index, vault)| {
            let revision = revision.clone();
            let barrier = barrier.clone();
            let command = f.update(&format!("writer-{index}"));
            let attachment = f.attachment(&Uuid::new_v4().to_string());
            std::thread::spawn(move || {
                barrier.wait();
                write(
                    &vault,
                    revision,
                    &Uuid::new_v4().to_string(),
                    vec![command],
                    vec![attachment],
                )
            })
        })
        .collect();
    let outcomes: Vec<_> = jobs.into_iter().map(|j| j.join().unwrap()).collect();
    assert_eq!(outcomes.iter().filter(|r| r.is_ok()).count(), 1);
    assert_eq!(
        outcomes
            .iter()
            .filter(|r| matches!(r, Err(MdbxFfiError::RevisionConflict)))
            .count(),
        1
    );
}

#[test]
fn receipt_rejects_tampered_operation_and_commit_metadata() {
    for column in ["request_hash", "integrity_tag"] {
        let f = Fixture::new();
        let id = Uuid::new_v4().to_string();
        write(
            &f.vault,
            f.vault.get_vault_revision().unwrap(),
            &id,
            vec![f.update("saved")],
            vec![],
        )
        .unwrap();
        let raw = rusqlite::Connection::open(f.dir.path().join("native.mdbx")).unwrap();
        raw.execute(
            &format!("UPDATE commit_operations SET {column} = X'00' WHERE operation_id = ?1"),
            [&id],
        )
        .unwrap();
        assert!(f.vault.get_operation_receipt(id).is_err());
    }
    let f = Fixture::new();
    let id = Uuid::new_v4().to_string();
    let saved = write(
        &f.vault,
        f.vault.get_vault_revision().unwrap(),
        &id,
        vec![f.update("saved")],
        vec![],
    )
    .unwrap();
    let raw = rusqlite::Connection::open(f.dir.path().join("native.mdbx")).unwrap();
    raw.execute(
        "UPDATE commits SET integrity_tag = X'00' WHERE commit_id = ?1",
        [&saved.operation.commit_id],
    )
    .unwrap();
    assert!(f.vault.get_operation_receipt(id).is_err());
}
