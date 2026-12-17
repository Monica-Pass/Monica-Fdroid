//! Optimistic editor writes. The causal frontier is checked inside the same
//! IMMEDIATE transaction as objects, history, branch heads and sync deltas.
use std::collections::BTreeMap;

use mdbx_storage::error::StorageError;
use mdbx_storage::repo::{
    BranchRepo, CommitContext, CommitOperation, OperationCoordinator, OperationExecution,
    WriteOperationRequest,
};
use sha2::{Digest, Sha256};

use super::{MdbxBranchInfo, MdbxFfiError, MdbxVault, MdbxWriteCommand, MdbxWriteOperationResult};

/// The complete causal frontier, captured before the reads used to edit.
/// Names are display metadata; immutable IDs select the write branch.
#[derive(Debug, Clone, uniffi::Record)]
pub struct MdbxVaultRevision {
    pub vault_id: String,
    pub branches: Vec<MdbxBranchInfo>,
}

pub(crate) struct PreparedRevision {
    vault_id: String,
    branch_id: String,
    heads: BTreeMap<String, String>,
}

impl PreparedRevision {
    pub(crate) fn new(
        vault: &MdbxVault,
        revision: MdbxVaultRevision,
        branch_id: String,
    ) -> Result<Self, MdbxFfiError> {
        if revision.vault_id != vault.vault_id
            || revision.branches.is_empty()
            || revision.branches.len() > 256
        {
            return Err(StorageError::Validation("invalid vault revision".into()).into());
        }
        let mut heads = BTreeMap::new();
        for branch in revision.branches {
            super::validate_uuid(&branch.branch_id, "branch_id")?;
            super::validate_uuid(&branch.head_commit_id, "head_commit_id")?;
            if heads
                .insert(branch.branch_id, branch.head_commit_id)
                .is_some()
            {
                return Err(StorageError::Validation("duplicate revision branch".into()).into());
            }
        }
        if !heads.contains_key(&branch_id) {
            return Err(
                StorageError::Validation("write branch missing from revision".into()).into(),
            );
        }
        Ok(Self {
            vault_id: revision.vault_id,
            branch_id,
            heads,
        })
    }

    pub(crate) fn guard_intent(&self, intent: &[u8]) -> Vec<u8> {
        let mut hash = Sha256::new();
        let mut part = |bytes: &[u8]| {
            hash.update((bytes.len() as u64).to_le_bytes());
            hash.update(bytes);
        };
        part(b"mdbx-guarded-native-operation-v1");
        part(self.vault_id.as_bytes());
        part(self.branch_id.as_bytes());
        for (id, head) in &self.heads {
            part(id.as_bytes());
            part(head.as_bytes());
        }
        part(intent);
        hash.finalize().to_vec()
    }

    pub(crate) fn check(
        &self,
        conn: &mdbx_storage::connection::VaultConnection,
    ) -> mdbx_storage::error::StorageResult<()> {
        let actual: BTreeMap<_, _> = BranchRepo::list(conn)?
            .into_iter()
            .map(|branch| (branch.branch_id, branch.head_commit_id))
            .collect();
        if actual != self.heads || conn.vault_id()? != self.vault_id {
            return Err(StorageError::RevisionConflict);
        }
        Ok(())
    }
}

#[uniffi::export]
impl MdbxVault {
    /// The same guarded atomic operation, with content-addressed external ciphertext.
    /// Object/attachment references, receipt and sync delta commit together. Rolled-back
    /// immutable ciphertext may remain unreferenced for the existing lease-aware GC.
    pub fn execute_guarded_external_native_operation_reported(
        &self,
        revision: MdbxVaultRevision,
        branch_id: String,
        operation_id: String,
        operation_kind: String,
        commands: Vec<MdbxWriteCommand>,
        attachment_commands: Vec<super::MdbxAttachmentBatchCommand>,
        limits: super::MdbxCompositeWriteOperationLimits,
    ) -> super::MdbxNativeWriteOutcome {
        let recovery_id = operation_id.clone();
        let execute = || -> Result<_, super::operation_outcome::NativeWriteFailure> {
            let guard = PreparedRevision::new(self, revision, branch_id.clone())?;
            super::write_facade::execute_native_write_operation_reported_with_storage(
                self,
                super::write_facade::CompositeWriteOperation {
                    branch_id: Some(branch_id),
                    operation_id,
                    operation_kind,
                    commands,
                    attachment_commands,
                    write_limits: limits.write_limits.into_internal()?,
                    attachment_limits: limits.attachment_limits,
                },
                Some(guard),
                true,
            )
        };
        super::operation_outcome::outcome(self, recovery_id, execute())
    }
    /// Report a checked rejection/rollback separately from an uncertain failure.
    /// The legacy throwing API and on-disk operation identities are unchanged.
    pub fn execute_guarded_native_operation_reported(
        &self,
        revision: MdbxVaultRevision,
        branch_id: String,
        operation_id: String,
        operation_kind: String,
        commands: Vec<MdbxWriteCommand>,
        attachment_commands: Vec<super::MdbxAttachmentBatchCommand>,
        limits: super::MdbxCompositeWriteOperationLimits,
    ) -> super::MdbxNativeWriteOutcome {
        let recovery_id = operation_id.clone();
        let execute = || -> Result<_, super::operation_outcome::NativeWriteFailure> {
            let guard = PreparedRevision::new(self, revision, branch_id.clone())?;
            super::write_facade::execute_native_write_operation_reported(
                self,
                super::write_facade::CompositeWriteOperation {
                    branch_id: Some(branch_id),
                    operation_id,
                    operation_kind,
                    commands,
                    attachment_commands,
                    write_limits: limits.write_limits.into_internal()?,
                    attachment_limits: limits.attachment_limits,
                },
                Some(guard),
            )
        };
        super::operation_outcome::outcome(self, recovery_id, execute())
    }

    /// Read before and after a group of native reads; matching frontiers establish
    /// a stable editor baseline. The write checks it again inside its transaction.
    pub fn get_vault_revision(&self) -> Result<MdbxVaultRevision, MdbxFfiError> {
        Ok(MdbxVaultRevision {
            vault_id: self.vault_id.clone(),
            branches: self.list_branches()?,
        })
    }

    /// Object-only, attachment-only or combined native mutation. Returns only
    /// committed identities: projection/disclosure is a separate, retryable read.
    pub fn execute_guarded_native_operation(
        &self,
        revision: MdbxVaultRevision,
        branch_id: String,
        operation_id: String,
        operation_kind: String,
        commands: Vec<MdbxWriteCommand>,
        attachment_commands: Vec<super::MdbxAttachmentBatchCommand>,
        limits: super::MdbxCompositeWriteOperationLimits,
    ) -> Result<super::MdbxNativeWriteResult, MdbxFfiError> {
        let guard = PreparedRevision::new(self, revision, branch_id.clone())?;
        super::write_facade::execute_native_write_operation(
            self,
            super::write_facade::CompositeWriteOperation {
                branch_id: Some(branch_id),
                operation_id,
                operation_kind,
                commands,
                attachment_commands,
                write_limits: limits.write_limits.into_internal()?,
                attachment_limits: limits.attachment_limits,
            },
            Some(guard),
        )
    }

    /// A stale editor never overwrites an intervening commit, including a commit
    /// on another branch. Replaying the same operation ID and intent is idempotent.
    pub fn execute_guarded_write_operation(
        &self,
        expected_vault_id: String,
        expected_branches: Vec<MdbxBranchInfo>,
        operation_id: String,
        commands: Vec<MdbxWriteCommand>,
    ) -> Result<MdbxWriteOperationResult, MdbxFfiError> {
        if expected_vault_id != self.vault_id
            || expected_branches.is_empty()
            || expected_branches.len() > 256
        {
            return Err(StorageError::Validation("invalid editor revision".into()).into());
        }
        let mut expected = BTreeMap::new();
        for branch in &expected_branches {
            super::validate_uuid(&branch.branch_id, "branch_id")?;
            super::validate_uuid(&branch.head_commit_id, "head_commit_id")?;
            if expected
                .insert(branch.branch_id.clone(), branch.head_commit_id.clone())
                .is_some()
            {
                return Err(StorageError::Validation("duplicate editor branch".into()).into());
            }
        }
        let main: Vec<_> = expected_branches
            .iter()
            .filter(|b| b.branch_name == "main")
            .collect();
        if main.len() != 1 {
            return Err(StorageError::Validation("editor branch is ambiguous".into()).into());
        }
        let prepared = OperationCoordinator::prepare(
            WriteOperationRequest::new(
                operation_id,
                "native-password-editor",
                commands.into_iter().map(Into::into).collect(),
            )
            .with_branch_id(main[0].branch_id.clone()),
        )?;
        let mut hash = Sha256::new();
        hash.update(b"mdbx-guarded-editor-v1");
        hash.update(expected_vault_id.as_bytes());
        for (id, head) in &expected {
            hash.update(id.as_bytes());
            hash.update(head.as_bytes());
        }
        hash.update(prepared.intent_hash());
        let operation = CommitOperation::new(
            prepared.operation_id(),
            prepared.operation_kind(),
            "",
            prepared.commit_kind(),
            prepared.change_scope(),
            prepared.changed_objects().to_vec(),
        )
        .with_branch_id(main[0].branch_id.clone())
        .with_intent_hash(hash.finalize().to_vec());
        let conn = self.conn.lock().map_err(MdbxFfiError::from)?;
        let ctx = CommitContext::new(self.device_id.clone());
        let execution = ctx.run_operation(&conn, operation, |scoped| {
            let actual: BTreeMap<_, _> = BranchRepo::list(&conn)?
                .into_iter()
                .map(|b| (b.branch_id, b.head_commit_id))
                .collect();
            if actual != expected || conn.vault_id()? != expected_vault_id {
                return Err(StorageError::ConstraintViolation(
                    "editor revision changed; reload before saving".into(),
                ));
            }
            prepared.apply(&conn, scoped)
        })?;
        let (commit_id, already_committed) = match execution {
            OperationExecution::Applied { commit_id, .. } => (commit_id, false),
            OperationExecution::AlreadyCommitted { commit_id } => (commit_id, true),
        };
        Ok(super::write_facade::write_operation_result(
            prepared.changed_objects(),
            commit_id,
            already_committed,
        ))
    }
}
