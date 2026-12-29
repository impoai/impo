"""Copy the committed GNM data into a Web build under content addresses. Nothing is downloaded."""
from hashlib import sha256
from pathlib import Path
import sys

output = Path(sys.argv[1])
output.mkdir(parents=True, exist_ok=True)
root = Path(__file__).parent
data = root.parent.parent / 'minigames' / 'gnm'
for name, digest in {
    'plan.json': 'c442d12f01afe56ee0fee746fff96ef6a38099c628e50c33f2ea47f3e2dacb40',
    'weights.bin': 'c48cced8f22fa3b0591772f0fbac66c90d41c82d8fa5092b97685ce6ecc923c5',
    'basis.bin': 'e637c26c48933e2276562d53ba225b25bb1857ccb875f1a4e203adf86e2f16b6',
}.items():
    content = (data / name).read_bytes()
    if sha256(content).hexdigest() != digest:
        raise ValueError('Changed GNM asset ' + name)
    (output / (digest + '.bin')).write_bytes(content)
(output / 'notices.txt').write_text('\n'.join((root / name).read_text() for name in
                                             ['NOTICE.txt', 'LICENSE-MIT.txt', 'LICENSE-APACHE.txt']))
