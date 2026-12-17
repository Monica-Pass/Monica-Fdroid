use mdbx_ffi::*;
use uuid::Uuid;

fn id() -> String {
    Uuid::new_v4().to_string()
}
fn limits() -> MdbxCompositeWriteOperationLimits {
    let mut limits = default_composite_write_operation_limits();
    limits.attachment_limits.max_plaintext_bytes_per_command = 64 * 1024 * 1024;
    limits.attachment_limits.max_plaintext_bytes = 64 * 1024 * 1024;
    limits
}
#[test]
fn external_content_boundaries_are_one_guarded_commit_and_replay_is_idempotent() {
    for bytes in [8, 9, 64].map(|m| m * 1024 * 1024) {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("source.mdbx");
        let v = create_vault_with_tiga_mode(
            path.to_string_lossy().into(),
            "synthetic".into(),
            "test".into(),
            MdbxTigaMode::Sky,
        )
        .unwrap();
        let folder = id();
        let object = id();
        let attachment = id();
        let operation = id();
        let revision = v.get_vault_revision().unwrap();
        let branch = revision
            .branches
            .iter()
            .find(|b| b.branch_name == "main")
            .unwrap()
            .branch_id
            .clone();
        let commands = vec![
            MdbxWriteCommand::CreateProject {
                project_id: folder.clone(),
                title: "Synthetic".into(),
            },
            MdbxWriteCommand::CreateEntry {
                entry_id: object.clone(),
                project_id: folder.clone(),
                entry_type: "login".into(),
                title: "With attachment".into(),
                payload_json: "{}".into(),
            },
        ];
        let content = (0..bytes).map(|n| (n % 251) as u8).collect::<Vec<_>>();
        let assets = vec![MdbxAttachmentBatchCommand::Create {
            attachment_id: attachment.clone(),
            project_id: folder,
            entry_id: Some(object),
            file_name: "synthetic.bin".into(),
            media_type: None,
            content: content.clone(),
        }];
        let count = v.diagnostics_summary().unwrap().commit_count;
        for already in [false, true] {
            let outcome = v.execute_guarded_external_native_operation_reported(
                revision.clone(),
                branch.clone(),
                operation.clone(),
                "external-native".into(),
                commands.clone(),
                assets.clone(),
                limits(),
            );
            let MdbxNativeWriteOutcome::Committed { result } = outcome else {
                panic!("external write failed: {outcome:?}")
            };
            assert_eq!(result.operation.already_committed, already);
            assert_eq!(v.diagnostics_summary().unwrap().commit_count, count + 1);
        }
        assert_eq!(
            v.get_attachment(attachment.clone())
                .unwrap()
                .unwrap()
                .storage_mode,
            "external-hash-ref"
        );
        drop(v);
        let peer = open_vault(
            path.to_string_lossy().into(),
            "synthetic".into(),
            "independent".into(),
        )
        .unwrap();
        assert_eq!(
            peer.read_attachment_content(attachment, bytes as u64)
                .unwrap(),
            content
        );
    }
}

#[test]
fn external_stale_revision_and_oversize_leave_objects_and_receipts_unchanged() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("source.mdbx");
    let v = create_vault_with_tiga_mode(
        path.to_string_lossy().into(),
        "synthetic".into(),
        "test".into(),
        MdbxTigaMode::Sky,
    )
    .unwrap();
    let folder = id();
    v.execute_write_operation(
        id(),
        "fixture".into(),
        vec![MdbxWriteCommand::CreateProject {
            project_id: folder.clone(),
            title: "Synthetic".into(),
        }],
    )
    .unwrap();
    let stale = v.get_vault_revision().unwrap();
    let branch = stale
        .branches
        .iter()
        .find(|b| b.branch_name == "main")
        .unwrap()
        .branch_id
        .clone();
    let peer = open_vault(
        path.to_string_lossy().into(),
        "synthetic".into(),
        "peer".into(),
    )
    .unwrap();
    peer.execute_write_operation(
        id(),
        "peer".into(),
        vec![MdbxWriteCommand::CreateProject {
            project_id: id(),
            title: "Peer change".into(),
        }],
    )
    .unwrap();
    let count = v.diagnostics_summary().unwrap().commit_count;
    for (revision, bytes, expected) in [
        (
            stale,
            9 * 1024 * 1024,
            MdbxNativeWriteFailureCode::RevisionConflict,
        ),
        (
            v.get_vault_revision().unwrap(),
            64 * 1024 * 1024 + 1,
            MdbxNativeWriteFailureCode::ResourceLimit,
        ),
    ] {
        let object = id();
        let attachment = id();
        let operation = id();
        let outcome = v.execute_guarded_external_native_operation_reported(
            revision,
            branch.clone(),
            operation.clone(),
            "reject".into(),
            vec![MdbxWriteCommand::CreateEntry {
                entry_id: object.clone(),
                project_id: folder.clone(),
                entry_type: "login".into(),
                title: "Must not exist".into(),
                payload_json: "{}".into(),
            }],
            vec![MdbxAttachmentBatchCommand::Create {
                attachment_id: attachment.clone(),
                project_id: folder.clone(),
                entry_id: Some(object.clone()),
                file_name: "synthetic.bin".into(),
                media_type: None,
                content: vec![42; bytes],
            }],
            limits(),
        );
        let MdbxNativeWriteOutcome::NotApplied { code } = outcome else {
            panic!("unexpected outcome: {outcome:?}")
        };
        assert_eq!(
            std::mem::discriminant(&code),
            std::mem::discriminant(&expected)
        );
        assert!(v.get_object_summary(object).unwrap().is_none());
        assert!(v.get_attachment(attachment).unwrap().is_none());
        assert!(v.get_operation_receipt(operation).unwrap().is_none());
        assert_eq!(v.diagnostics_summary().unwrap().commit_count, count);
    }
}
