"""Offline SQL-source coverage fixtures; all files stay in the project test workspace."""
from pathlib import Path
import importlib.util
import tempfile
import unittest


SCRIPT = Path(__file__).with_name('verify-host-schema.py')
SPEC = importlib.util.spec_from_file_location('verify_host_schema', SCRIPT)
SCHEMA = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(SCHEMA)


class SourceCoverageTest(unittest.TestCase):
    def fixture(self):
        base = SCRIPT.parent.parent / '.tmp/test-data/host-schema'
        base.mkdir(parents=True, exist_ok=True)
        root = Path(tempfile.mkdtemp(prefix='coverage-', dir=base))
        source = root / 'src/main/kotlin/example'
        source.mkdir(parents=True)
        return root, source

    def test_folder_and_future_source_files_are_scanned_without_a_filename_allowlist(self):
        root, source = self.fixture()
        folder = 'SELECT vri, addedTime, isActive, customName FROM Folder ORDER BY addedTime ASC'
        (source / 'SpwLibraryFolderBridge.kt').write_text('val query = "' + folder + '"', encoding='utf-8')
        nested = source / 'future'
        nested.mkdir()
        (nested / 'NewBridge.kt').write_text('val query = """SELECT id\n FROM Track WHERE id = ?"""', encoding='utf-8')
        (source / 'Other.kt').write_text('val plain = "not SQL"', encoding='utf-8')
        self.assertCountEqual([folder, 'SELECT id FROM Track WHERE id = ?'], SCHEMA.source_queries(root))

    def test_empty_coverage_fails_instead_of_reporting_success(self):
        root, _ = self.fixture()
        with self.assertRaisesRegex(ValueError, 'No source SQL found'):
            SCHEMA.source_queries(root)


if __name__ == '__main__':
    unittest.main()
