//! Independent backups preserve the database plus its authenticated ciphertext references.
//! The database is published last. Existing output artifacts are never overwritten.
use crate::blob_lifecycle::{collect_backup_blob_references, BlobLifecycleLimits};
use mdbx_storage_snapshot::backup::{BackupService, VaultBackupInfo};
use mdbx_storage_core::{
    blob_store::{EncryptedBlobStore, FileSystemBlobStore},
    connection::VaultConnection,
    error::{StorageError, StorageResult},
};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::{
    fs,
    io::{self, Read, Write},
    path::{Path, PathBuf},
};

#[derive(Serialize, Deserialize)]
struct Manifest {
    format: String,
    vault_id: String,
    database_sha256: String,
    database_bytes: u64,
    content_checkpoint: Vec<u8>,
    blobs: Vec<Blob>,
}
#[derive(Serialize, Deserialize)]
struct Blob {
    id: String,
    bytes: u64,
}

fn suffix(path: &Path, value: &str) -> PathBuf {
    let mut name = path.as_os_str().to_os_string();
    name.push(value);
    PathBuf::from(name)
}
fn absent(path: &Path) -> StorageResult<()> {
    match fs::symlink_metadata(path) {
        Ok(_) => {
            Err(io::Error::new(io::ErrorKind::AlreadyExists, "backup destination exists").into())
        }
        Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(()),
        Err(e) => Err(e.into()),
    }
}
fn digest_file(path: &Path) -> StorageResult<String> {
    let mut input = fs::File::open(path)?;
    let mut hash = Sha256::new();
    let mut buffer = [0u8; 65536];
    loop {
        let n = input.read(&mut buffer)?;
        if n == 0 {
            break;
        }
        hash.update(&buffer[..n]);
    }
    Ok(format!("{:x}", hash.finalize()))
}

/// Verify the sealed backup before restoring. The unlocked database is authoritative
/// for required references; editing the JSON manifest cannot hide a missing blob.
pub fn restore_complete_copy(
    conn: &VaultConnection,
    destination: &Path,
) -> StorageResult<VaultBackupInfo> {
    let source: String = conn.inner().query_row(
        "SELECT file FROM pragma_database_list WHERE name='main'",
        [],
        |r| r.get(0),
    )?;
    let source = Path::new(&source);
    let manifest = suffix(source, ".backup.json");
    let metadata = fs::symlink_metadata(&manifest)?;
    if !metadata.is_file() || metadata.file_type().is_symlink() || metadata.len() > 64 * 1024 * 1024
    {
        return Err(StorageError::Validation(
            "invalid complete backup manifest".into(),
        ));
    }
    let document: Manifest =
        serde_json::from_reader(fs::File::open(manifest)?.take(64 * 1024 * 1024 + 1))
            .map_err(|_| StorageError::Validation("invalid complete backup manifest".into()))?;
    if document.format != "mdbx-complete-backup-v1" || document.vault_id != conn.vault_id()? {
        return Err(StorageError::Validation(
            "complete backup database does not match manifest".into(),
        ));
    }
    conn.with_read_transaction(|| {
        // Opening a SQLite file can legitimately change header/WAL bytes. Authenticate
        // the exact logical content instead of comparing mutable physical layout.
        mdbx_storage_snapshot::vault_content_manifest::VaultContentManifestService::verify(
            conn,
            &document.content_checkpoint,
        )?;
        let inventory = collect_backup_blob_references(conn, BlobLifecycleLimits::default())?;
        let declared: std::collections::BTreeMap<_, _> = document
            .blobs
            .iter()
            .map(|b| (b.id.as_str(), b.bytes))
            .collect();
        if declared.len() != document.blobs.len() || declared.len() != inventory.blobs.len() {
            return Err(StorageError::Validation(
                "complete backup reference count mismatch".into(),
            ));
        }
        let store = conn.external_blob_store()?;
        for (id, maximum) in inventory.blobs {
            let bytes = store.get(&id, maximum)?;
            if declared.get(id.as_str()) != Some(&(bytes.len() as u64)) {
                return Err(StorageError::Validation(
                    "complete backup reference mismatch".into(),
                ));
            }
        }
        create_complete_copy(conn, destination)
    })
}

/// The returned file size describes the database; the adjacent `.backup.json` lists every blob.
/// No total 1-GiB ceiling: memory is bounded per encrypted chunk, with a bounded reference count.
pub fn create_complete_copy(
    conn: &VaultConnection,
    destination: &Path,
) -> StorageResult<VaultBackupInfo> {
    create_complete_copy_impl(conn, destination, None)
}

/// An independent recovery family can reuse its verified immutable ciphertext.
/// The cache must belong to that backup family, never to the source vault. Each
/// published backup still has its own complete companion namespace.
pub fn create_recovery_copy(
    conn: &VaultConnection,
    destination: &Path,
) -> StorageResult<VaultBackupInfo> {
    create_complete_copy_impl(conn, destination, Some(".mdbx-recovery-ciphertext"))
}

// Only consume files owned by this backup's private staging directory. As in
// BackupService, prefer a no-replace rename on Android where links may be denied.
fn publish_staged(source: &Path, destination: &Path) -> io::Result<()> {
    tempfile::TempPath::try_from_path(source)?
        .persist_noclobber(destination)
        .map_err(|error| error.error)
}

fn create_complete_copy_impl(
    conn: &VaultConnection,
    destination: &Path,
    cache_name: Option<&str>,
) -> StorageResult<VaultBackupInfo> {
    let parent = fs::canonicalize(
        destination
            .parent()
            .filter(|p| !p.as_os_str().is_empty())
            .unwrap_or_else(|| Path::new(".")),
    )?;
    let destination = parent.join(
        destination
            .file_name()
            .ok_or_else(|| StorageError::Validation("invalid backup path".into()))?,
    );
    let blobs = suffix(&destination, ".blobs");
    let manifest = suffix(&destination, ".backup.json");
    for path in [
        &destination,
        &blobs,
        &manifest,
        &suffix(&destination, "-wal"),
        &suffix(&destination, "-shm"),
    ] {
        absent(path)?;
    }
    // Stage all members in one private directory; final database publication is no-clobber.
    let staging = tempfile::tempdir_in(&parent)?;
    let staged_database = staging.path().join("vault.mdbx");
    let staged_blobs = staging.path().join("vault.mdbx.blobs");
    let staged_manifest = staging.path().join("manifest.json");
    let (info, has_blobs) = conn.with_read_transaction(|| {
        let inventory = collect_backup_blob_references(conn, BlobLifecycleLimits::default())?;
        let source = conn.external_blob_store()?;
        let target = FileSystemBlobStore::new(&staged_blobs);
        let cache = cache_name.map(|name| FileSystemBlobStore::new(parent.join(name)));
        let mut copied = Vec::with_capacity(inventory.blobs.len());
        for (id, maximum) in inventory.blobs {
            let file = source.blob_path(&id)?;
            for directory in [
                source.root(),
                file.parent().unwrap().parent().unwrap(),
                file.parent().unwrap(),
            ] {
                let metadata = fs::symlink_metadata(directory)?;
                if !metadata.is_dir() || metadata.file_type().is_symlink() {
                    return Err(StorageError::Validation(
                        "invalid backup blob directory".into(),
                    ));
                }
            }
            let bytes = source.get(&id, maximum)?;
            if let Some(cache) = &cache {
                match fs::create_dir(cache.root()) {
                    Ok(()) => {}
                    Err(e) if e.kind() == io::ErrorKind::AlreadyExists => {}
                    Err(e) => return Err(e.into()),
                }
                let metadata = fs::symlink_metadata(cache.root())?;
                if !metadata.is_dir()
                    || metadata.file_type().is_symlink()
                    || fs::canonicalize(cache.root())?
                        == fs::canonicalize(source.root()).unwrap_or_default()
                {
                    return Err(StorageError::Validation(
                        "invalid recovery ciphertext cache".into(),
                    ));
                }
                // put is create-only and checks a pre-existing content-addressed file.
                // No mutable source file is shared with any recovery artifact.
                cache.put(&id, &bytes)?;
                cache.get(&id, maximum)?;
                let target_file = target.blob_path(&id)?;
                fs::create_dir_all(target_file.parent().unwrap())?;
                fs::hard_link(cache.blob_path(&id)?, target_file)?;
            } else {
                target.put(&id, &bytes)?;
            }
            target.get(&id, maximum)?;
            copied.push(Blob {
                id,
                bytes: bytes.len() as u64,
            });
        }
        let info = BackupService::create_portable_copy(conn, &staged_database)?;
        let has_blobs = !copied.is_empty();
        let document = Manifest {
            format: "mdbx-complete-backup-v1".into(),
            vault_id: info.vault_id.clone(),
            database_sha256: digest_file(&staged_database)?,
            database_bytes: info.file_size_bytes,
            content_checkpoint: mdbx_storage_snapshot::vault_content_manifest::VaultContentManifestService::issue(
                conn,
            )?,
            blobs: copied,
        };
        let mut output = fs::OpenOptions::new()
            .write(true)
            .create_new(true)
            .open(&staged_manifest)?;
        serde_json::to_writer(&mut output, &document)
            .map_err(|e| StorageError::Validation(e.to_string()))?;
        output.flush()?;
        output.sync_all()?;
        Ok((info, has_blobs))
    })?;
    let mut own_blobs = false;
    let mut own_manifest = false;
    let published = (|| {
        // Reserve the final directory exclusively. Copy ciphertext without replacing foreign paths.
        if has_blobs {
            fs::create_dir(&blobs)?;
            own_blobs = true;
            let staged = FileSystemBlobStore::new(&staged_blobs);
            let target = FileSystemBlobStore::new(&blobs);
            let document: Manifest = serde_json::from_reader(fs::File::open(&staged_manifest)?)
                .map_err(|e| StorageError::Validation(e.to_string()))?;
            for blob in document.blobs {
                let source = staged.blob_path(&blob.id)?;
                let destination = target.blob_path(&blob.id)?;
                fs::create_dir_all(destination.parent().unwrap())?;
                publish_staged(&source, &destination)?;
            }
        } else {
            absent(&blobs)?;
        }
        publish_staged(&staged_manifest, &manifest)?;
        own_manifest = true;
        absent(&suffix(&destination, "-wal"))?;
        absent(&suffix(&destination, "-shm"))?;
        publish_staged(&staged_database, &destination)?;
        Ok(info)
    })();
    if published.is_err() {
        if own_manifest {
            let _ = fs::remove_file(&manifest);
        }
        if own_blobs {
            let _ = fs::remove_dir_all(&blobs);
        }
    }
    published
}
