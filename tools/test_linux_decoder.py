import hashlib
import io
import json
import struct
import tempfile
import unittest
import warnings
import zipfile
from pathlib import Path
from verify_linux_decoder import RESOURCE, MANIFEST, spec, verify_artifact, verify_source, verify_stream

class DecoderPackageTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        hdr = bytearray(64); hdr[:6] = b"\x7fELF\x02\x01"; struct.pack_into("<H", hdr, 18, 62)
        self.data = bytes(hdr) + b"synthetic-package-test"
        self.row = {"ffmpeg":{"magic":"ELF","size":len(self.data),"sha256":hashlib.sha256(self.data).hexdigest()}}
        self.expected = spec(self.row)
        self.source = self.root / "desktop/src/main/resources/decoder"
        self.source.mkdir(parents=True)
        (self.source/"manifest.json").write_text(json.dumps(self.row))
        (self.source/"ffmpeg").write_bytes(self.data)
        self.app = self.root/"image"
        (self.app/"lib/app").mkdir(parents=True)
    def write_jar(self, filename="app.jar", content=None, row=None, duplicate=False):
        path = self.app/"lib/app"/filename
        with zipfile.ZipFile(path, "w") as z:
            z.writestr(MANIFEST,json.dumps(self.row if row is None else row))
            z.writestr(RESOURCE,self.data if content is None else content)
            if duplicate:
                with warnings.catch_warnings():
                    warnings.simplefilter("ignore", UserWarning)
                    z.writestr(RESOURCE,self.data)
        return path
    def test_real_structure_source_and_jpackage(self):
        self.assertEqual(verify_source(self.root)[0],self.expected)
        self.write_jar()
        self.assertEqual(verify_artifact(self.app,self.expected)["bytes"],len(self.data))
    def test_pointer_is_a_practical_error(self):
        (self.source/"ffmpeg").write_bytes(b"version https://git-lfs.github.com/spec/v1\noid sha256:test\n")
        with self.assertRaisesRegex(ValueError,"Git LFS pointer"):verify_source(self.root)
    def test_wrong_bytes_or_abi(self):
        for data,msg in ((self.data[:-1]+b"X","SHA-256"),(b"MZ"+self.data[2:],"x86-64")):
            with self.subTest(msg=msg), self.assertRaisesRegex(ValueError,msg):verify_stream(io.BytesIO(data),self.expected,"test")
    def test_pointer_only_in_packaged_jar_fails(self):
        self.write_jar(content=b"version https://git-lfs.github.com/spec/v1\noid sha256:test\n")
        with self.assertRaisesRegex(ValueError,"Git LFS pointer"):verify_artifact(self.app,self.expected)
    def test_missing_or_duplicate_binaries_fail(self):
        with self.assertRaisesRegex(ValueError,"found 0"):verify_artifact(self.app,self.expected)
        self.write_jar();self.write_jar("second.jar")
        with self.assertRaisesRegex(ValueError,"found 2"):verify_artifact(self.app,self.expected)
    def test_packaged_manifest_matches_reference(self):
        self.write_jar(row={"ffmpeg":{**self.row["ffmpeg"],"sha256":"0"*64}})
        with self.assertRaisesRegex(ValueError,"disagrees"):verify_artifact(self.app,self.expected)
    def test_duplicate_member_of_one_jar(self):
        self.write_jar(duplicate=True)
        with self.assertRaisesRegex(ValueError,"duplicated"):verify_artifact(self.app,self.expected)

if __name__ == "__main__":
    unittest.main()
