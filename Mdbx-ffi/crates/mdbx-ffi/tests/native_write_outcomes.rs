use mdbx_ffi::*;
use uuid::Uuid;

fn id() -> String {
    Uuid::new_v4().to_string()
}

#[test]
fn rejected_operation_reports_not_applied_and_next_write_can_commit() {
    let dir = tempfile::tempdir().unwrap();
    let vault = create_vault_with_tiga_mode(
        dir.path().join("outcome.mdbx").display().to_string(),
        "synthetic-outcome".into(),
        "test".into(),
        MdbxTigaMode::Sky,
    )
    .unwrap();
    let revision = vault.get_vault_revision().unwrap();
    let branch = revision
        .branches
        .iter()
        .find(|b| b.branch_name == "main")
        .unwrap()
        .branch_id
        .clone();
    let operation = id();
    let commands = (0..257)
        .map(|_| MdbxWriteCommand::CreateProject {
            project_id: id(),
            title: "test".into(),
        })
        .collect();
    let result = vault.execute_guarded_native_operation_reported(
        revision.clone(),
        branch.clone(),
        operation.clone(),
        "test".into(),
        commands,
        vec![],
        default_composite_write_operation_limits(),
    );
    assert!(
        matches!(result, MdbxNativeWriteOutcome::NotApplied { .. }),
        "{result:?}"
    );
    assert!(vault.get_operation_receipt(operation).unwrap().is_none());
    let accepted = id();
    let project = id();
    let command = MdbxWriteCommand::CreateProject {
        project_id: project.clone(),
        title: "test".into(),
    };
    let result = vault.execute_guarded_native_operation_reported(
        revision.clone(),
        branch.clone(),
        accepted.clone(),
        "test".into(),
        vec![command.clone()],
        vec![],
        default_composite_write_operation_limits(),
    );
    let MdbxNativeWriteOutcome::Committed { result } = result else {
        panic!("{result:?}")
    };
    assert!(!result.operation.already_committed);
    let replay = vault.execute_guarded_native_operation_reported(
        revision,
        branch,
        accepted,
        "test".into(),
        vec![command],
        vec![],
        default_composite_write_operation_limits(),
    );
    let MdbxNativeWriteOutcome::Committed { result: replay } = replay else {
        panic!("{replay:?}")
    };
    assert!(replay.operation.already_committed);
    assert_eq!(replay.operation.commit_id, result.operation.commit_id);
    assert!(vault.get_collection_summary(project).unwrap().is_some());
}

#[test]
fn changed_retry_of_committed_id_is_never_reported_as_not_applied() {
    let dir = tempfile::tempdir().unwrap();
    let vault = create_vault_with_tiga_mode(
        dir.path().join("retry.mdbx").display().to_string(),
        "synthetic-outcome".into(),
        "test".into(),
        MdbxTigaMode::Sky,
    )
    .unwrap();
    let revision = vault.get_vault_revision().unwrap();
    let branch = revision
        .branches
        .iter()
        .find(|b| b.branch_name == "main")
        .unwrap()
        .branch_id
        .clone();
    let operation = id();
    let result = vault.execute_guarded_native_operation_reported(
        revision.clone(),
        branch.clone(),
        operation.clone(),
        "test".into(),
        vec![MdbxWriteCommand::CreateProject {
            project_id: id(),
            title: "test".into(),
        }],
        vec![],
        default_composite_write_operation_limits(),
    );
    assert!(matches!(result, MdbxNativeWriteOutcome::Committed { .. }));
    let result = vault.execute_guarded_native_operation_reported(
        revision,
        branch,
        operation.clone(),
        "test".into(),
        vec![],
        vec![],
        default_composite_write_operation_limits(),
    );
    assert!(
        matches!(result, MdbxNativeWriteOutcome::Unknown { .. }),
        "{result:?}"
    );
    assert!(vault.get_operation_receipt(operation).unwrap().is_some());
}

#[test]
fn rolled_back_batch_reports_not_applied_and_preserves_future_fields() {
    let dir = tempfile::tempdir().unwrap();
    let vault = create_vault_with_tiga_mode(
        dir.path().join("rollback.mdbx").display().to_string(),
        "synthetic-outcome".into(),
        "test".into(),
        MdbxTigaMode::Sky,
    )
    .unwrap();
    let project = vault.create_project("test".into()).unwrap().project_id;
    let revision = vault.get_vault_revision().unwrap();
    let branch = revision
        .branches
        .iter()
        .find(|b| b.branch_name == "main")
        .unwrap()
        .branch_id
        .clone();
    let object = id();
    let create = MdbxWriteCommand::CreateObject { object_id: object.clone(), collection_id: project.clone(),
        object_type_id: "com.example.future".into(), title: "test".into(), payload_schema_version: 7,
        payload_json: r#"{"future":{"precise":900719925474099312345,"null":null,"empty":""},"$serde_json::private::Number":"ordinary"}"#.into() };
    let result = vault.execute_guarded_native_operation_reported(
        revision.clone(),
        branch.clone(),
        id(),
        "rollback".into(),
        vec![
            create.clone(),
            MdbxWriteCommand::DeleteEntry {
                entry_id: id(),
                project_id: project.clone(),
            },
        ],
        vec![],
        default_composite_write_operation_limits(),
    );
    assert!(
        matches!(result, MdbxNativeWriteOutcome::NotApplied { .. }),
        "{result:?}"
    );
    assert!(vault.get_object_summary(object.clone()).unwrap().is_none());
    let result = vault.execute_guarded_native_operation_reported(
        revision,
        branch,
        id(),
        "future".into(),
        vec![create],
        vec![],
        default_composite_write_operation_limits(),
    );
    assert!(
        matches!(result, MdbxNativeWriteOutcome::Committed { .. }),
        "{result:?}"
    );
    let record = vault.get_object(project, object).unwrap().unwrap();
    assert_eq!(record.payload_schema_version, 7);
    assert!(record.payload_json.contains("900719925474099312345"));
    assert!(record.payload_json.contains("$serde_json::private::Number"));
}
