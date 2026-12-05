use std::fs::{self, OpenOptions};
use std::io::{self, Write};
use std::path::Path;
use std::sync::atomic::{AtomicU64, Ordering};

static NEXT_FILE: AtomicU64 = AtomicU64::new(0);

/// 同目录写完再替换；任何失败都保留旧目标和可供恢复的中间文件。
pub(crate) fn replace(path: &Path, bytes: &[u8]) -> io::Result<()> {
    replace_with(path, |file| file.write_all(bytes))
}

fn replace_with(
    path: &Path,
    write: impl FnOnce(&mut fs::File) -> io::Result<()>,
) -> io::Result<()> {
    let parent = path
        .parent()
        .filter(|p| !p.as_os_str().is_empty())
        .unwrap_or(Path::new("."));
    let mut name = path
        .file_name()
        .ok_or_else(|| io::Error::new(io::ErrorKind::InvalidInput, "missing file name"))?
        .to_os_string();
    name.push(format!(
        ".{}.{}.tmp",
        std::process::id(),
        NEXT_FILE.fetch_add(1, Ordering::Relaxed)
    ));
    let temporary = parent.join(name);
    let mut file = OpenOptions::new()
        .create_new(true)
        .write(true)
        .open(&temporary)?;
    write(&mut file)?;
    file.sync_all()?;
    drop(file);
    // std::fs::rename 在 Windows 使用支持替换的原生操作；不先删除旧目标。
    fs::rename(temporary, path)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn target() -> std::path::PathBuf {
        let root = Path::new(env!("CARGO_MANIFEST_DIR")).join("../.tmp/test-data");
        let dir = root.join(format!(
            "skill-{}-{}",
            std::process::id(),
            NEXT_FILE.fetch_add(1, Ordering::Relaxed)
        ));
        fs::create_dir_all(&dir).unwrap();
        dir.join("SKILL.md")
    }

    #[test]
    fn replaces_existing_and_creates_missing_target() {
        let path = target();
        replace(&path, b"original").unwrap();
        replace(&path, b"replacement").unwrap();
        assert_eq!(fs::read(&path).unwrap(), b"replacement");
    }

    #[test]
    fn interrupted_write_preserves_original() {
        let path = target();
        fs::write(&path, b"original custom content").unwrap();
        let result = replace_with(&path, |file| {
            file.write_all(b"partial")?;
            Err(io::Error::other("injected write failure"))
        });
        assert!(result.is_err());
        assert_eq!(fs::read(&path).unwrap(), b"original custom content");
        assert_eq!(fs::read_dir(path.parent().unwrap()).unwrap().count(), 2);
    }

    #[cfg(windows)]
    #[test]
    fn sharing_failure_preserves_original() {
        use std::os::windows::fs::OpenOptionsExt;
        let path = target();
        fs::write(&path, b"original").unwrap();
        let _locked = OpenOptions::new()
            .read(true)
            .share_mode(0)
            .open(&path)
            .unwrap();
        assert!(replace(&path, b"replacement").is_err());
        // 独占句柄释放后检查原件。
        drop(_locked);
        assert_eq!(fs::read(&path).unwrap(), b"original");
    }
}
