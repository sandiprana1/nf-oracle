#!/usr/bin/env python3
"""Credential-free verification of a standalone nf-oracle distribution."""
import hashlib,json,sys,zipfile
from pathlib import Path,PurePosixPath
from email.parser import Parser

def verify(path):
    with zipfile.ZipFile(path) as archive:
        names=archive.namelist()
        if len(names)!=len(set(names)):raise ValueError('Duplicate archive entries')
        for name in names:
            p=PurePosixPath(name)
            if p.is_absolute() or '..' in p.parts or '\\' in name:raise ValueError('Unsafe archive path')
            if p.name.startswith(('nextflow-','nf-commons-','slf4j-api-')) and p.suffix=='.jar':raise ValueError('Host-provided runtime must not be bundled: '+name)
        manifests=[n for n in names if n.endswith('META-INF/MANIFEST.MF')]
        if len(manifests)!=1:raise ValueError('Expected one discoverable plugin manifest')
        manifest=Parser().parsestr(archive.read(manifests[0]).decode())
        for key,expected in [('Plugin-Id','nf-oracle'),('Plugin-Class','nextflow.cloud.oracle.OraclePlugin')]:
            if manifest.get(key)!=expected:raise ValueError('Incorrect '+key)
        if not manifest.get('Plugin-Version') or not manifest.get('Plugin-Requires'):raise ValueError('Missing version/compatibility metadata')
        indexes=[n for n in names if n.endswith('META-INF/extensions.idx')]
        if len(indexes)!=1:raise ValueError('Expected one extension index')
        extensions=archive.read(indexes[0]).decode()
        for name in ['nextflow.cloud.oracle.batch.OciBatchExecutor','nextflow.cloud.oracle.config.OciConfig','nextflow.cloud.oracle.nio.OciPathFactory','nextflow.cloud.oracle.nio.OciPathSerializer']:
            if name not in extensions:raise ValueError('Missing extension '+name)
        capabilities=[n for n in names if n.endswith('META-INF/nf-oracle-capabilities.json')]
        if len(capabilities)!=1:raise ValueError('Missing runtime capability contract')
        contract=json.loads(archive.read(capabilities[0]))
        if contract['plugin_version']!=manifest['Plugin-Version']:raise ValueError('Manifest/runtime version mismatch')
        if manifest['Plugin-Requires']!='>='+contract['nextflow_version']:raise ValueError('Nextflow baseline differs from reviewed runtime contract')
        if not any(n.endswith('META-INF/spec.json') for n in names):raise ValueError('Generated plugin configuration spec is missing')
        for name in ['COPYING', 'NOTICE', 'THIRD_PARTY_NOTICES.md', 'licenses/inventory.json']:
            if 'classes/META-INF/'+name not in names:raise ValueError('Missing packaged license material: '+name)
        inventory=json.loads(archive.read('classes/META-INF/licenses/inventory.json'))
        for name, expected in inventory['file_sha256'].items():
            entry='classes/META-INF/'+name
            if entry not in names or hashlib.sha256(archive.read(entry)).hexdigest()!=expected:
                raise ValueError('Missing or altered license evidence: '+name)
        recorded={c['file']:c for c in inventory['components'] if c['ecosystem']=='Maven'}
        jars={n.rsplit('/',1)[-1]:n for n in names if n.endswith('.jar')}
        if set(jars)!=set(recorded):raise ValueError('Packaged dependencies differ from license inventory')
        for name, component in recorded.items():
            if hashlib.sha256(archive.read(jars[name])).hexdigest()!=component['sha256']:
                raise ValueError('Packaged dependency hash differs from license inventory: '+name)
        return {'plugin':manifest['Plugin-Id'],'version':manifest['Plugin-Version'],'entries':len(names),'status':'PASSED'}
if __name__=='__main__':print(json.dumps(verify(Path(sys.argv[1])),sort_keys=True))
