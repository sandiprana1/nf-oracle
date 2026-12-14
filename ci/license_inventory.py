#!/usr/bin/env python3
"""Collect attributable license evidence; does not confer publication authorization."""
import argparse, hashlib, io, json, os, re, subprocess, sys, urllib.request, xml.etree.ElementTree as ET, zipfile
from pathlib import Path
from concurrent.futures import ThreadPoolExecutor

ROOT = Path(__file__).resolve().parents[1]
CACHE = ROOT / '.release-work/maven'
NS = {'m':'http://maven.apache.org/POM/4.0.0'}

def fetch(url):
    target = CACHE / hashlib.sha256(url.encode()).hexdigest()
    if target.exists(): return target.read_bytes()
    CACHE.mkdir(parents=True, exist_ok=True)
    req=urllib.request.Request(url, headers={'User-Agent':'nf-oracle-release-audit/1'})
    with urllib.request.urlopen(req, timeout=45) as response: data=response.read(12*1024*1024)
    target.write_bytes(data)
    return data

def pom_licenses(group, name, version, depth=0):
    if depth>8: raise ValueError('POM parent recursion exceeded')
    url=f'https://repo.maven.apache.org/maven2/{group.replace(".","/")}/{name}/{version}/{name}-{version}.pom'
    data=fetch(url); root=ET.fromstring(data)
    values=[]
    for node in root.findall('m:licenses/m:license',NS):
        values.append({'name':node.findtext('m:name',default='',namespaces=NS).strip(), 'url':node.findtext('m:url',default='',namespaces=NS).strip()})
    if not values:
        parent=root.find('m:parent',NS)
        if parent is not None:
            values, _ = pom_licenses(*(parent.findtext('m:'+key,namespaces=NS) for key in ['groupId','artifactId','version']), depth+1)
    return values, url

def spdx(name, url=''):
    # Match declared names before URL hints: a license URL may describe several alternatives.
    n=name.lower(); u=url.lower()
    if 'universal permissive' in n:return 'UPL-1.0'
    if 'cddl +' in n:return None  # retain combined declaration verbatim; requires manual choice/review
    if 'classpath' in n or 'w/ cpe' in n:return 'GPL-2.0-only WITH Classpath-exception-2.0'
    if 'apache' in n:return 'Apache-2.0'
    if 'cddl' in n:return 'CDDL-1.1' if '1.1' in n else 'CDDL-1.0'
    if 'edl' in n:return 'BSD-3-Clause'
    if 'eclipse' in n or 'epl' in n:return 'EPL-2.0' if '2.0' in n else 'EPL-1.0'
    if 'mpl' in n or 'mozilla' in n:return 'MPL-1.1' if '1.1' in n else 'MPL-2.0'
    if 'lgpl' in n or 'lesser general' in n:return 'LGPL-2.1-only'
    if 'bsd' in n:return 'BSD-2-Clause' if '2-clause' in n else 'BSD-3-Clause'
    if n.strip() in ['mit','the mit license','mit license']:return 'MIT'
    if 'creativecommons.org/publicdomain/zero/1.0' in u:return 'CC0-1.0'
    if 'copyright-documents-19990405' in u:return 'W3C-19980720'
    return None

def write_text_license(identifier):
    if ' WITH ' in identifier:
        license_id,exception=identifier.split(' WITH ')
        write_text_license(license_id)
        dest=ROOT/'licenses/texts'/f'{exception}.txt'
        if not dest.exists():dest.write_bytes(fetch(f'https://raw.githubusercontent.com/spdx/license-list-data/main/text/{exception}.txt'))
        return
    dest=ROOT/'licenses/texts'/f'{identifier}.txt'
    if not dest.exists():dest.write_bytes(fetch(f'https://raw.githubusercontent.com/spdx/license-list-data/main/text/{identifier}.txt'))

def java_component(dep):
    identity=f'{dep["group"]}:{dep["name"]}:{dep["version"]}'
    location=ROOT/'licenses/maven'/identity.replace(':','__');location.mkdir(parents=True,exist_ok=True)
    licenses,pom_url=pom_licenses(dep['group'],dep['name'],dep['version'])
    jars=list((ROOT/'.release-work/gradle-home/caches/modules-2/files-2.1'/dep['group']/dep['name']/dep['version']).glob('*/*.jar'))
    jar=next((p for p in jars if p.name==dep['file']),None)
    if jar is None:raise ValueError('Resolved dependency JAR missing: '+identity)
    if hashlib.sha256(jar.read_bytes()).hexdigest()!=dep['sha256']:raise ValueError('Dependency hash mismatch: '+identity)
    files=[]
    with zipfile.ZipFile(jar) as archive:
        for name in archive.namelist():
            if name.endswith('/'):continue
            leaf=Path(name).name.upper()
            if leaf.startswith(('LICENSE','NOTICE','COPYING','COPYRIGHT')) and not leaf.endswith('.CLASS'):
                dest=location/re.sub(r'[^A-Za-z0-9._-]','_',name)
                dest.write_bytes(archive.read(name));files.append(str(dest.relative_to(ROOT)))
    if not files:
        # Retain upstream source headers when a published binary omits its legal files.
        source_url=pom_url[:-4]+'-sources.jar'
        try:
            with zipfile.ZipFile(io.BytesIO(fetch(source_url))) as sources:
                headers=[]
                for name in sources.namelist():
                    if not name.endswith(('.java','.groovy')):continue
                    text=sources.read(name).decode('utf-8',errors='replace')
                    head=text[:text.find('package ')] if 'package ' in text else text[:4000]
                    if 'opyright' in head or 'icense' in head:headers.append(head.strip())
                if headers:
                    dest=location/'UPSTREAM-SOURCE-HEADERS.txt'
                    dest.write_text('Source archive: '+source_url+'\n\n'+'\n\n'.join(sorted(set(headers)))+'\n')
                    files.append(str(dest.relative_to(ROOT)))
        except Exception as error:
            raise RuntimeError('Cannot retain missing upstream attribution for '+identity) from error
    for item in licenses:item['spdx']=spdx(item['name'],item['url'])
    return dict(dep, ecosystem='Maven', identity=identity, purl=f'pkg:maven/{dep["group"]}/{dep["name"]}@{dep["version"]}', licenses=licenses, metadata_url=pom_url, metadata_sha256=hashlib.sha256(fetch(pom_url)).hexdigest(), notice_files=files)

def json_stream(text):
    decoder=json.JSONDecoder();text=text.lstrip()
    while text:
        item,pos=decoder.raw_decode(text);yield item;text=text[pos:].lstrip()

def collect():
    (ROOT/'licenses/texts').mkdir(parents=True,exist_ok=True)
    dependencies=json.loads((ROOT/'build/release-evidence/runtime-dependencies.json').read_text())['dependencies']
    with ThreadPoolExecutor(max_workers=6) as pool:components=list(pool.map(java_component,dependencies))
    env=dict(os.environ, CGO_ENABLED='0', GOOS='linux', GOARCH='amd64')
    raw=subprocess.check_output(['go','list','-deps','-json','./cmd/nxf-oci-agent'],cwd=ROOT/'agent',env=env,text=True)
    modules={pkg['Module']['Path']:pkg['Module'] for pkg in json_stream(raw) if pkg.get('Module')}
    for mod in modules.values():
        if mod.get('Main'):continue
        if 'Dir' not in mod:raise ValueError('Run go mod download first: '+mod['Path'])
        dest=ROOT/'licenses/go'/re.sub(r'[^A-Za-z0-9._-]','_',mod['Path']+'@'+mod['Version']);dest.mkdir(parents=True,exist_ok=True)
        files=[]
        for src in Path(mod['Dir']).iterdir():
            if src.is_file() and src.name.upper().startswith(('LICENSE','NOTICE','COPYING','COPYRIGHT','PATENTS')):
                target=dest/src.name;target.write_bytes(src.read_bytes());files.append(str(target.relative_to(ROOT)))
        if not files:raise ValueError('No module license evidence: '+mod['Path'])
        components.append({'ecosystem':'Go','identity':mod['Path']+'@'+mod['Version'],'name':mod['Path'],'version':mod['Version'],'purl':f'pkg:golang/{mod["Path"]}@{mod["Version"]}','go_sum':mod.get('Sum'),'notice_files':files,'licenses':[]})
    goroot=Path(subprocess.check_output(['go','env','GOROOT'],text=True).strip()); dest=ROOT/'licenses/go-toolchain';dest.mkdir(exist_ok=True)
    for name in ['LICENSE','PATENTS']:
        if (goroot/name).exists(): (dest/name).write_bytes((goroot/name).read_bytes())
    unknown=[]
    for component in components:
        for item in component['licenses']:
            if item['spdx']:write_text_license(item['spdx'])
            else:unknown.append({'component':component['identity'],'license':item})
        if component['ecosystem']=='Maven' and not component['licenses']:unknown.append({'component':component['identity'],'license':None})
    data={'schema_version':1,'interpretation':'Declared metadata and retained license texts; no legal or provider-authorization attestation. Go inventory covers modules selected by the Linux AMD64 agent dependency graph; binary SBOM reports actual linked modules. Multiple Maven licenses are retained as declared; no automatic license choice is made.','components':sorted(components,key=lambda c:c['identity']),'unresolved':unknown,'file_sha256':{str(p.relative_to(ROOT)):hashlib.sha256(p.read_bytes()).hexdigest() for p in sorted((ROOT/'licenses').rglob('*')) if p.is_file() and p.name!='inventory.json'}}
    (ROOT/'licenses/inventory.json').write_text(json.dumps(data,indent=2)+'\n')
    lines=['# Third-party notices','','This distribution contains third-party software. Existing notices and declared license metadata are retained under `licenses/`. The plugin itself is Apache-2.0. Dependency terms remain applicable; this inventory does not relicense dependencies.','','Multiple license declarations are reproduced without automatically selecting an alternative. Go module notices cover the Linux agent dependency graph; use the agent SBOM for modules linked into a specific binary. The Go toolchain/standard-library license is retained separately.','','| Component | Declared license / evidence |','| --- | --- |']
    for c in data['components']:
        names='; '.join(x['name'] for x in c['licenses']) or 'See retained upstream module license'
        evidence=c['notice_files'][0] if c['notice_files'] else 'licenses/inventory.json'
        lines.append(f'| `{c["identity"]}` | {names} ([evidence]({evidence})) |')
    (ROOT/'THIRD_PARTY_NOTICES.md').write_text('\n'.join(lines)+'\n')
    print(json.dumps({'components':len(components),'unresolved_declarations':len(unknown)}))
    # Unmapped declarations are retained verbatim for review; missing component metadata remains fatal.
    return 1 if any(v['license'] is None for v in unknown) else 0

if __name__=='__main__':sys.exit(collect())
