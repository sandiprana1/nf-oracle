#!/usr/bin/env python3
"""Download reviewed audit binaries to the ignored project-local tool directory."""
import hashlib,io,json,platform,tarfile,urllib.request
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1]
pins=json.loads((ROOT/'ci/audit-tools.json').read_text())
system=platform.system().lower();arch={'aarch64':'arm64','arm64':'arm64','x86_64':'amd64','AMD64':'amd64'}.get(platform.machine(),platform.machine());key=system+'-'+arch
out=ROOT/'.release-work/tools';out.mkdir(parents=True,exist_ok=True)
for name,pin in pins['tools'].items():
    artifact=pin['artifacts'][key]
    request=urllib.request.Request(artifact['url'],headers={'User-Agent':'nf-oracle-release-audit/1'})
    with urllib.request.urlopen(request,timeout=120) as response:data=response.read(180*1024*1024)
    if hashlib.sha256(data).hexdigest()!=artifact['sha256']:raise ValueError('Audit tool checksum mismatch: '+name)
    with tarfile.open(fileobj=io.BytesIO(data),mode='r:gz') as archive:
        member=next(x for x in archive.getmembers() if x.isfile() and Path(x.name).name==name)
        binary=archive.extractfile(member).read();target=out/name;target.write_bytes(binary);target.chmod(0o755)
    (out/(name+'-receipt.json')).write_text(json.dumps(dict(artifact,tool=name,version=pin['version'],binary_sha256=hashlib.sha256(binary).hexdigest()),indent=2)+'\n')
    print(name,pin['version'])
