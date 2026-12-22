"""Check the line endings that a Windows-style checkout gives Linux containers."""
from pathlib import Path
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]


class ShellCheckoutTest(unittest.TestCase):
    def test_autocrlf_preserves_lf_for_shell_scripts_and_gradlew(self):
        paths = subprocess.check_output(
            ['git', 'ls-files', '-z', '--', '*.sh', 'gradlew'], cwd=ROOT,
        ).decode().rstrip('\0').split('\0')
        self.assertIn('scripts/seed-popups/migrate.sh', paths)
        self.assertIn('gradlew', paths)
        with tempfile.TemporaryDirectory() as temp:
            subprocess.run([
                'git', '-c', 'core.autocrlf=true', 'checkout-index',
                '--prefix=' + Path(temp).as_posix() + '/', '--', *paths,
            ], cwd=ROOT, check=True)
            for path in paths:
                with self.subTest(path=path):
                    self.assertFalse(b'\r\n' in (Path(temp) / path).read_bytes(), path)


if __name__ == '__main__':
    unittest.main()
