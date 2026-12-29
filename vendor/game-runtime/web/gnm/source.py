"""Rebuild minigames/gnm from the verified public releases: source.py <folder> <cache>. Outputs are named by SHA-256 in the order plan, weights, basis."""
from hashlib import sha256
from io import BytesIO
import json
from pathlib import Path
import subprocess
import sys
from zipfile import ZipFile

output = Path(sys.argv[1])
output.mkdir(parents=True, exist_ok=True)
cache = Path(sys.argv[2])
cache.mkdir(parents=True, exist_ok=True)
tracker = 'https://raw.githubusercontent.com/d-nyamkhuu/gnm-tracker/e08e484bece40b1e5a53c2f0935c8eef03cd0216/public/models/'
google = 'https://huggingface.co/google/'

def source(url, digest, local):
    dest = cache / local
    data = dest.read_bytes() if dest.is_file() else b''
    if sha256(data).hexdigest() != digest:
        data = subprocess.check_output(['curl', '-fsSL', '--proto', '=https', '--max-time', '150',
                                        '--max-filesize', '55000000', url])
        if sha256(data).hexdigest() != digest:
            raise ValueError('Unverified GNM asset ' + local)
        dest.write_bytes(data)
    return data

def emit(data):
    digest = sha256(data).hexdigest()
    (output / (digest + '.bin')).write_bytes(data)
    print(digest, len(data))

emit(source(tracker + 'glr_wgsl_plan.json', 'c442d12f01afe56ee0fee746fff96ef6a38099c628e50c33f2ea47f3e2dacb40', 'tracker-glr_wgsl_plan.json'))
emit(source(tracker + 'glr_wgsl_fp16.bin', 'c48cced8f22fa3b0591772f0fbac66c90d41c82d8fa5092b97685ce6ecc923c5', 'tracker-glr_wgsl_fp16.bin'))
metadata = source(google + 'glr-v4/resolve/e7139c988ea7c1c6f0fc481fc0a5d7198f0f217a/v4_0/tflite/glr_head_small/metadata.json',
                  '6e3426d4e9d84eeef0fc6fd29b00ed01ce7ea57d7da85e729a00c16bf41102b2', 'meta.json')
vertices = json.loads(metadata)['signatures'][0]['tasks'][0]['landmarks']['landmark_indices']
archive = source(google + 'gnm-v4/resolve/8d61589a34a9d2edbaf29a36bf280421f3aab632/v4_0/gnm_head.npz',
                 '89bfb586614cf9baf7afbbe552877d6e96ea9d1877117fb8d01ebca0b0a2fc44', 'gnm_head.npz')
with ZipFile(BytesIO(archive)) as z:
    def extract(name, modes):
        raw = z.read(name + '.npy')
        header = 10 + int.from_bytes(raw[8:10], 'little')
        if b"'<f4'" not in raw[:header] or b"'fortran_order': False" not in raw[:header]:
            raise ValueError('Unknown array format')
        return b''.join(raw[pos:pos+12] for mode in modes for index in vertices
                        for pos in [header + (mode * 17821 + index) * 12])
    emit(extract('template_vertex_positions', [0]) + extract('expression_basis', range(200, 232)))
