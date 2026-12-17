use mdbx_ffi::*;
use uuid::Uuid;

fn id() -> String {
    Uuid::new_v4().to_string()
}
fn device() -> MdbxDeviceContext {
    MdbxDeviceContext {
        assurance: MdbxDeviceAssurance::Standard,
        secure_clipboard_available: true,
        screen_capture_protection_available: true,
        secure_temp_files_available: true,
    }
}

#[test]
fn archive_authenticates_before_copy_and_preserves_original_bytes() {
    let dir = tempfile::tempdir().unwrap();
    let path = |name: &str| dir.path().join(name).to_string_lossy().into_owned();
    let password = "synthetic archive password".to_owned();
    let vault = create_vault(path("source"), password.clone(), id()).unwrap();
    vault.create_project("Original".into()).unwrap();
    let archive = path("archive.mdbx");
    let destination = path("copy.mdbx");
    let info = vault.create_backup(archive.clone()).unwrap();
    let original = std::fs::read(&archive).unwrap();
    let restore = |pw| restore_vault_archive(archive.clone(), destination.clone(), Some(pw), None);
    assert!(restore("wrong".into()).is_err());
    assert!(!std::path::Path::new(&destination).exists());
    assert_eq!(restore(password.clone()).unwrap().vault_id, info.vault_id);
    assert_eq!(std::fs::read(&archive).unwrap(), original);
    let copy = open_vault(destination, password, id()).unwrap();
    assert_eq!(copy.info().vault_id, info.vault_id);
    copy.create_project("Writable".into()).unwrap();
}

#[test]
fn complete_backup_restores_current_and_snapshot_blobs_without_original_files() {
    let dir = tempfile::tempdir().unwrap();
    let source = dir.path().join("source.mdbx");
    let backup = dir.path().join("backup.mdbx");
    let vault = create_vault_with_tiga_mode(
        source.to_string_lossy().into(),
        "synthetic-backup".into(),
        "backup-test".into(),
        MdbxTigaMode::Sky,
    )
    .unwrap();
    let folder = id();
    let object = id();
    let attachment = id();
    vault.execute_write_operation(id(),"fixture".into(),vec![
        MdbxWriteCommand::CreateProject { project_id:folder.clone(),title:"Synthetic".into() },
        MdbxWriteCommand::CreateEntry { entry_id:object.clone(),project_id:folder.clone(),entry_type:"com.example.future".into(),title:"Opaque".into(),payload_json:r#"{"exact":900719925474099312345,"future":[null,false,{"x":1.234567890123456789}]}"#.into() }
    ]).unwrap();
    let old = b"synthetic old attachment".to_vec();
    let new = b"synthetic new attachment".to_vec();
    vault
        .create_attachment_with_external_content(
            id(),
            MdbxAttachmentCreateRequest {
                attachment_id: attachment.clone(),
                project_id: folder,
                entry_id: Some(object),
                file_name: "synthetic.bin".into(),
                media_type: None,
            },
            old.clone(),
            default_attachment_content_limits(),
        )
        .unwrap();
    let snapshot = vault
        .create_manual_snapshot("before replacement".into(), device())
        .unwrap();
    vault
        .replace_attachment_external_content(
            id(),
            attachment.clone(),
            new.clone(),
            default_attachment_content_limits(),
        )
        .unwrap();
    vault
        .create_backup(backup.to_string_lossy().into())
        .unwrap();
    drop(vault);
    // The backup must stand on its own even when the original namespace is unavailable.
    std::fs::rename(&source, dir.path().join("hidden-source")).unwrap();
    std::fs::rename(
        dir.path().join("source.mdbx.blobs"),
        dir.path().join("hidden-blobs"),
    )
    .unwrap();
    let restored = open_vault(
        backup.to_string_lossy().into(),
        "synthetic-backup".into(),
        "independent-restore".into(),
    )
    .unwrap();
    let independent = dir.path().join("restored.mdbx");
    restored
        .restore_complete_backup(independent.to_string_lossy().into())
        .unwrap();
    assert!(restored
        .restore_complete_backup(independent.to_string_lossy().into())
        .is_err());
    assert_eq!(
        restored
            .read_attachment_content(attachment.clone(), 1024)
            .unwrap(),
        new
    );
    restored
        .restore_snapshot(snapshot.snapshot_id, device())
        .unwrap();
    assert_eq!(
        restored.read_attachment_content(attachment, 1024).unwrap(),
        old
    );
}

#[test]
fn missing_ciphertext_fails_before_backup_is_published_and_existing_output_is_retained() {
    let dir = tempfile::tempdir().unwrap();
    let source = dir.path().join("source.mdbx");
    let backup = dir.path().join("backup.mdbx");
    let v = create_vault_with_tiga_mode(
        source.to_string_lossy().into(),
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
    v.create_attachment_with_external_content(
        id(),
        MdbxAttachmentCreateRequest {
            attachment_id: id(),
            project_id: folder,
            entry_id: None,
            file_name: "x".into(),
            media_type: None,
        },
        vec![4; 1024],
        default_attachment_content_limits(),
    )
    .unwrap();
    std::fs::rename(
        dir.path().join("source.mdbx.blobs"),
        dir.path().join("hidden"),
    )
    .unwrap();
    assert!(v.create_backup(backup.to_string_lossy().into()).is_err());
    assert!(!backup.exists());
    assert!(!dir.path().join("backup.mdbx.blobs").exists());
    std::fs::write(&backup, b"keep").unwrap();
    assert!(v.create_backup(backup.to_string_lossy().into()).is_err());
    assert_eq!(std::fs::read(backup).unwrap(), b"keep");
}

#[test]
fn historical_blobs_without_snapshot_are_retained_and_corruption_is_rejected() {
    let dir = tempfile::tempdir().unwrap();
    let source = dir.path().join("source.mdbx");
    let backup = dir.path().join("backup.mdbx");
    let vault = create_vault_with_tiga_mode(
        source.to_string_lossy().into(),
        "synthetic".into(),
        "history-test".into(),
        MdbxTigaMode::Sky,
    )
    .unwrap();
    let folder = id();
    let attachment = id();
    vault
        .execute_write_operation(
            id(),
            "fixture".into(),
            vec![MdbxWriteCommand::CreateProject {
                project_id: folder.clone(),
                title: "Synthetic".into(),
            }],
        )
        .unwrap();
    vault
        .create_attachment_with_external_content(
            id(),
            MdbxAttachmentCreateRequest {
                attachment_id: attachment.clone(),
                project_id: folder,
                entry_id: None,
                file_name: "x".into(),
                media_type: None,
            },
            vec![1; 1024],
            default_attachment_content_limits(),
        )
        .unwrap();
    vault
        .replace_attachment_external_content(
            id(),
            attachment.clone(),
            vec![2; 1024],
            default_attachment_content_limits(),
        )
        .unwrap();
    vault
        .create_backup(backup.to_string_lossy().into())
        .unwrap();
    let manifest_path = dir.path().join("backup.mdbx.backup.json");
    let original = std::fs::read(&manifest_path).unwrap();
    let mut document: serde_json::Value = serde_json::from_slice(&original).unwrap();
    assert!(
        document["blobs"].as_array().unwrap().len() >= 2,
        "old ciphertext must survive without a managed snapshot"
    );
    let opened = open_vault(
        backup.to_string_lossy().into(),
        "synthetic".into(),
        "verify".into(),
    )
    .unwrap();
    document["blobs"] = serde_json::json!([]);
    std::fs::write(&manifest_path, serde_json::to_vec(&document).unwrap()).unwrap();
    let failed = dir.path().join("must-not-exist.mdbx");
    assert!(opened
        .restore_complete_backup(failed.to_string_lossy().into())
        .is_err());
    assert!(!failed.exists());
    std::fs::write(&manifest_path, original).unwrap();
    // Corrupt a referenced ciphertext file, including when it only belongs to history.
    fn first_file(path: &std::path::Path) -> Option<std::path::PathBuf> {
        for item in std::fs::read_dir(path).unwrap() {
            let p = item.unwrap().path();
            if p.is_file() {
                return Some(p);
            }
            if p.is_dir() {
                if let Some(file) = first_file(&p) {
                    return Some(file);
                }
            }
        }
        None
    }
    let file = first_file(&dir.path().join("backup.mdbx.blobs")).unwrap();
    let mut bytes = std::fs::read(&file).unwrap();
    bytes[0] ^= 1;
    std::fs::write(file, bytes).unwrap();
    assert!(opened
        .restore_complete_backup(failed.to_string_lossy().into())
        .is_err());
    assert!(!failed.exists());
    assert_eq!(
        vault.read_attachment_content(attachment, 2048).unwrap(),
        vec![2; 1024],
        "backup ciphertext must be independent from the original"
    );
}
