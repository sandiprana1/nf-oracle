"""Regression checks for release archive integrity; no cloud calls."""
import io,json,tempfile,unittest,zipfile
from pathlib import Path
from verify_package import verify
ROOT=Path(__file__).resolve().parents[1]
class PackageVerificationTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        version=(ROOT/'VERSION').read_text().strip()
        with zipfile.ZipFile(ROOT/f'build/distributions/nf-oracle-{version}.zip') as archive:cls.entries={n:archive.read(n) for n in archive.namelist()}
    def archive(self,entries):
        stream=io.BytesIO()
        with zipfile.ZipFile(stream,'w') as archive:
            for name,data in entries.items():archive.writestr(name,data)
        stream.seek(0);return stream
    def test_built_package_passes(self):self.assertEqual(verify(self.archive(self.entries))['status'],'PASSED')
    def test_missing_license_rejected(self):
        entries=dict(self.entries);entries.pop('classes/META-INF/COPYING')
        with self.assertRaisesRegex(ValueError,'license'):verify(self.archive(entries))
    def test_changed_dependency_rejected(self):
        entries=dict(self.entries);name=next(n for n in entries if n.endswith('.jar'));entries[name]+=b'changed'
        with self.assertRaisesRegex(ValueError,'hash'):verify(self.archive(entries))
    def test_changed_notice_rejected(self):
        entries=dict(self.entries);name=next(n for n in entries if n.startswith('classes/META-INF/licenses/') and n.endswith('.txt'));entries[name]+=b'changed'
        with self.assertRaisesRegex(ValueError,'license evidence'):verify(self.archive(entries))
    def test_unsafe_path_rejected(self):
        entries=dict(self.entries);entries['../escape']=b'x'
        with self.assertRaisesRegex(ValueError,'Unsafe'):verify(self.archive(entries))
    def test_version_disagreement_rejected(self):
        entries=dict(self.entries);name='classes/META-INF/nf-oracle-capabilities.json';c=json.loads(entries[name]);c['plugin_version']='0.0.0';entries[name]=json.dumps(c).encode()
        with self.assertRaisesRegex(ValueError,'version mismatch'):verify(self.archive(entries))
    def test_host_runtime_rejected(self):
        entries=dict(self.entries);entries['lib/slf4j-api-2.0.jar']=b'x'
        with self.assertRaisesRegex(ValueError,'Host-provided'):verify(self.archive(entries))
if __name__=='__main__':unittest.main()
