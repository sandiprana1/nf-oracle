#!/usr/bin/env python3
"""Build local, deterministic agent archives and checksums. Never uploads/publishes."""
import gzip,hashlib,io,json,os,shutil,tarfile
from pathlib import Path
from verify_package import verify
ROOT=Path(__file__).resolve().parents[1]
version=(ROOT/'VERSION').read_text().strip();out=ROOT/'build/release';out.mkdir(parents=True,exist_ok=True)
plugin=ROOT/f'build/distributions/nf-oracle-{version}.zip';verify(plugin);shutil.copy2(plugin,out/plugin.name)
epoch=int(os.environ.get('SOURCE_DATE_EPOCH','0'))
for arch in ['amd64','arm64']:
    binary=ROOT/f'agent/build/nxf-oci-agent-linux-{arch}'
    if not binary.is_file():raise ValueError('Missing Linux agent binary: '+arch)
    paths=[(binary,'nxf-oci-agent')]+[(ROOT/n,n) for n in ['COPYING','NOTICE','THIRD_PARTY_NOTICES.md','runtime-release.json','AGENT_INSTALL.md']]
    paths += [(p,str(p.relative_to(ROOT))) for p in sorted((ROOT/'licenses').rglob('*')) if p.is_file()]
    sbom=out/f'nxf-oci-agent-linux-{arch}.cdx.json'
    if not sbom.exists():raise ValueError('Generate agent SBOM before bundling: '+arch)
    paths.append((sbom,'sbom.cdx.json'))
    target=out/f'nxf-oci-agent-{version}-linux-{arch}.tar.gz'
    with target.open('wb') as file:
        with gzip.GzipFile(fileobj=file,mode='wb',mtime=epoch,filename='') as compressed:
            with tarfile.open(fileobj=compressed,mode='w') as archive:
                for source,name in paths:
                    data=source.read_bytes();info=tarfile.TarInfo(name);info.size=len(data);info.mtime=epoch;info.mode=0o755 if name=='nxf-oci-agent' else 0o644
                    archive.addfile(info,io.BytesIO(data))
artifacts=sorted(p for p in out.iterdir() if p.is_file() and p.name!='SHA256SUMS')
(out/'SHA256SUMS').write_text(''.join(hashlib.sha256(p.read_bytes()).hexdigest()+'  '+p.name+'\n' for p in artifacts))
print(json.dumps({'status':'BUILT_LOCALLY','version':version,'files':[p.name for p in artifacts]}))
