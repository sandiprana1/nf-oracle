#!/usr/bin/env python3
"""Fail on drift between locked runtime dependencies and retained license evidence."""
import hashlib,json
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1]
def verify():
    inventory=json.loads((ROOT/'licenses/inventory.json').read_text())
    current=json.loads((ROOT/'build/release-evidence/runtime-dependencies.json').read_text())['dependencies']
    recorded={c['file']:c for c in inventory['components'] if c['ecosystem']=='Maven'}
    if set(recorded)!={c['file'] for c in current}:raise ValueError('Dependency set changed; refresh and review licenses')
    for c in current:
        if c['sha256']!=recorded[c['file']]['sha256']:raise ValueError('Dependency hash changed: '+c['file'])
    for name,expected in inventory['file_sha256'].items():
        p=(ROOT/name).resolve()
        if (ROOT/'licenses') not in p.parents or hashlib.sha256(p.read_bytes()).hexdigest()!=expected:raise ValueError('License evidence changed: '+name)
    for name in ['COPYING','NOTICE','THIRD_PARTY_NOTICES.md']:
        if not (ROOT/name).read_text().strip():raise ValueError('Missing legal material: '+name)
    return {'status':'PASSED','maven_components':len(recorded),'manual_metadata_review':len(inventory['unresolved'])}
if __name__=='__main__':print(json.dumps(verify(),sort_keys=True))
