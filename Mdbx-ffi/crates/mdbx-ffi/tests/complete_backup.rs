use mdbx_ffi::*;
use uuid::Uuid;

fn id() -> String { Uuid::new_v4().to_string() }
fn device() -> MdbxDeviceContext {
    MdbxDeviceContext { assurance: MdbxDeviceAssurance::Standard, secure_clipboard_available: true,
        screen_capture_protection_available: true, secure_temp_files_available: true }
}

#[test]
fn complete_backup_restores_current_and_snapshot_blobs_without_original_files() {
    let dir=tempfile::tempdir().unwrap();
    let source=dir.path().join("source.mdbx");
    let backup=dir.path().join("backup.mdbx");
    let vault=create_vault_with_tiga_mode(source.to_string_lossy().into(),"synthetic-backup".into(),"backup-test".into(),MdbxTigaMode::Sky).unwrap();
    let folder=id(); let object=id(); let attachment=id();
    vault.execute_write_operation(id(),"fixture".into(),vec![
        MdbxWriteCommand::CreateProject { project_id:folder.clone(),title:"Synthetic".into() },
        MdbxWriteCommand::CreateEntry { entry_id:object.clone(),project_id:folder.clone(),entry_type:"com.example.future".into(),title:"Opaque".into(),payload_json:r#"{"exact":900719925474099312345,"future":[null,false,{"x":1.234567890123456789}]}"#.into() }
    ]).unwrap();
    let old=b"synthetic old attachment".to_vec(); let new=b"synthetic new attachment".to_vec();
    vault.create_attachment_with_external_content(id(),MdbxAttachmentCreateRequest {
        attachment_id:attachment.clone(),project_id:folder,entry_id:Some(object),file_name:"synthetic.bin".into(),media_type:None
    },old.clone(),default_attachment_content_limits()).unwrap();
    let snapshot=vault.create_manual_snapshot("before replacement".into(),device()).unwrap();
    vault.replace_attachment_external_content(id(),attachment.clone(),new.clone(),default_attachment_content_limits()).unwrap();
    vault.create_backup(backup.to_string_lossy().into()).unwrap();
    drop(vault);
    // The backup must stand on its own even when the original namespace is unavailable.
    std::fs::rename(&source,dir.path().join("hidden-source")).unwrap();
    std::fs::rename(dir.path().join("source.mdbx.blobs"),dir.path().join("hidden-blobs")).unwrap();
    let restored=open_vault(backup.to_string_lossy().into(),"synthetic-backup".into(),"independent-restore".into()).unwrap();
    let independent=dir.path().join("restored.mdbx");
    restored.restore_complete_backup(independent.to_string_lossy().into()).unwrap();
    assert!(restored.restore_complete_backup(independent.to_string_lossy().into()).is_err());
    assert_eq!(restored.read_attachment_content(attachment.clone(),1024).unwrap(),new);
    restored.restore_snapshot(snapshot.snapshot_id,device()).unwrap();
    assert_eq!(restored.read_attachment_content(attachment,1024).unwrap(),old);
}

#[test]
fn missing_ciphertext_fails_before_backup_is_published_and_existing_output_is_retained() {
    let dir=tempfile::tempdir().unwrap();let source=dir.path().join("source.mdbx");let backup=dir.path().join("backup.mdbx");
    let v=create_vault_with_tiga_mode(source.to_string_lossy().into(),"synthetic".into(),"test".into(),MdbxTigaMode::Sky).unwrap();
    let folder=id();v.execute_write_operation(id(),"fixture".into(),vec![MdbxWriteCommand::CreateProject{project_id:folder.clone(),title:"Synthetic".into()}]).unwrap();
    v.create_attachment_with_external_content(id(),MdbxAttachmentCreateRequest{attachment_id:id(),project_id:folder,entry_id:None,file_name:"x".into(),media_type:None},vec![4;1024],default_attachment_content_limits()).unwrap();
    std::fs::rename(dir.path().join("source.mdbx.blobs"),dir.path().join("hidden")).unwrap();
    assert!(v.create_backup(backup.to_string_lossy().into()).is_err());assert!(!backup.exists());assert!(!dir.path().join("backup.mdbx.blobs").exists());
    std::fs::write(&backup,b"keep").unwrap();
    assert!(v.create_backup(backup.to_string_lossy().into()).is_err());assert_eq!(std::fs::read(backup).unwrap(),b"keep");
}
