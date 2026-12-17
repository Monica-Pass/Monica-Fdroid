use super::{MdbxFfiError, MdbxNativeWriteResult, MdbxVault};
use mdbx_storage::error::StorageError;
use mdbx_storage::repo::OperationCoordinatorError;

/// Stable categories, without payloads, paths or engine exception strings.
#[derive(Debug, Clone, Copy, uniffi::Enum)]
pub enum MdbxNativeWriteFailureCode {
    Validation,
    ResourceLimit,
    RevisionConflict,
    Storage,
}

/// NotApplied describes this invocation in this opened copy. Callers must still
/// verify their durable source identity and retain material for unknown results.
#[derive(Debug, Clone, uniffi::Enum)]
pub enum MdbxNativeWriteOutcome {
    Committed { result: MdbxNativeWriteResult },
    NotApplied { code: MdbxNativeWriteFailureCode },
    Unknown { code: MdbxNativeWriteFailureCode },
}

pub(crate) struct NativeWriteFailure {
    pub error: MdbxFfiError,
    pub code: MdbxNativeWriteFailureCode,
    pub not_applied: bool,
}

impl From<MdbxFfiError> for NativeWriteFailure {
    fn from(error: MdbxFfiError) -> Self {
        let code = match &error {
            MdbxFfiError::RevisionConflict => MdbxNativeWriteFailureCode::RevisionConflict,
            MdbxFfiError::Serialization { .. } => MdbxNativeWriteFailureCode::Validation,
            _ => MdbxNativeWriteFailureCode::Storage,
        };
        Self {
            error,
            code,
            not_applied: true,
        }
    }
}

impl From<StorageError> for NativeWriteFailure {
    fn from(error: StorageError) -> Self {
        let code = match &error {
            StorageError::ResourceLimit { .. } => MdbxNativeWriteFailureCode::ResourceLimit,
            StorageError::RevisionConflict => MdbxNativeWriteFailureCode::RevisionConflict,
            StorageError::Validation(_) => MdbxNativeWriteFailureCode::Validation,
            _ => MdbxNativeWriteFailureCode::Storage,
        };
        Self {
            error: error.into(),
            code,
            not_applied: true,
        }
    }
}

impl From<OperationCoordinatorError> for NativeWriteFailure {
    fn from(error: OperationCoordinatorError) -> Self {
        match error {
            OperationCoordinatorError::Storage(error) => error.into(),
            other => MdbxFfiError::from(other).into(),
        }
    }
}

pub(crate) fn outcome(
    vault: &MdbxVault,
    operation_id: String,
    result: Result<MdbxNativeWriteResult, NativeWriteFailure>,
) -> MdbxNativeWriteOutcome {
    match result {
        Ok(result) => MdbxNativeWriteOutcome::Committed { result },
        Err(failure) => {
            // A changed retry may fail preflight although this ID already committed.
            // An absent receipt alone never promotes an unknown result.
            if failure.not_applied && matches!(vault.get_operation_receipt(operation_id), Ok(None))
            {
                MdbxNativeWriteOutcome::NotApplied { code: failure.code }
            } else {
                MdbxNativeWriteOutcome::Unknown { code: failure.code }
            }
        }
    }
}
