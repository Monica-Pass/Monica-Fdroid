//! cargo run -p mdbx-ffi --example guarded_complete_backup
//! Synthetic, isolated example: guarded external-content commit, receipt, complete restore.
use mdbx_ffi::*;
use uuid::Uuid;
fn id() -> String {
    Uuid::new_v4().to_string()
}
fn main() -> Result<(), Box<dyn std::error::Error>> {
    let dir = tempfile::tempdir()?;
    let source = dir.path().join("synthetic.mdbx");
    let vault = create_vault_with_tiga_mode(
        source.to_string_lossy().into(),
        "synthetic-example-password".into(),
        "example".into(),
        MdbxTigaMode::Sky,
    )?;
    assert!(mdbx_runtime_capabilities()
        .iter()
        .any(|v| v == "guarded-external-native-operation-v1"));
    let revision = vault.get_vault_revision()?;
    let branch = revision
        .branches
        .iter()
        .find(|v| v.branch_name == "main")
        .unwrap()
        .branch_id
        .clone();
    let operation = id();
    let folder = id();
    let object = id();
    let file = id();
    let commands = vec![
        MdbxWriteCommand::CreateProject {
            project_id: folder.clone(),
            title: "Example".into(),
        },
        MdbxWriteCommand::CreateObject {
            object_id: object.clone(),
            collection_id: folder.clone(),
            object_type_id: "com.example.future".into(),
            title: "Opaque data".into(),
            payload_json:
                r#"{"precise":123456789012345678901234567890,"future":{"enabled":false}}"#.into(),
            payload_schema_version: 7,
        },
    ];
    let attachments = vec![MdbxAttachmentBatchCommand::Create {
        attachment_id: file.clone(),
        project_id: folder,
        entry_id: Some(object),
        file_name: "synthetic.txt".into(),
        media_type: Some("text/plain".into()),
        content: b"synthetic attachment".to_vec(),
    }];
    let outcome = vault.execute_guarded_external_native_operation_reported(
        revision,
        branch,
        operation.clone(),
        "example-save".into(),
        commands,
        attachments,
        default_composite_write_operation_limits(),
    );
    assert!(matches!(outcome, MdbxNativeWriteOutcome::Committed { .. }));
    assert!(vault.get_operation_receipt(operation)?.is_some());
    let backup = dir.path().join("complete.mdbx");
    vault.create_backup(backup.to_string_lossy().into())?;
    let opened = open_vault(
        backup.to_string_lossy().into(),
        "synthetic-example-password".into(),
        "restore".into(),
    )?;
    let restored = dir.path().join("independent.mdbx");
    opened.restore_complete_backup(restored.to_string_lossy().into())?;
    let reader = open_vault(
        restored.to_string_lossy().into(),
        "synthetic-example-password".into(),
        "independent".into(),
    )?;
    assert_eq!(
        reader.read_attachment_content(file, 1024)?,
        b"synthetic attachment"
    );
    println!("Guarded commit, receipt and independent complete restore verified.");
    Ok(())
}
