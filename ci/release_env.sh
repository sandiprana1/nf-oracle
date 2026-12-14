# Source from the nf-oracle project root before local release checks.
# All writable tool caches and temporary files remain in this project.
test -f runtime-release.json || { echo "Run from the nf-oracle project root" >&2; return 1; }
export NF_ORACLE_RELEASE_ROOT="$PWD"
export GRADLE_USER_HOME="$PWD/.release-work/gradle-home"
export TMPDIR="$PWD/.release-work/tmp"
export JAVA_TOOL_OPTIONS="-Djava.io.tmpdir=$TMPDIR"
export GOCACHE="$PWD/.release-work/go-cache"
export GOMODCACHE="$PWD/.release-work/go-mod"
export GOPATH="$PWD/.release-work/go-path"
export GOTELEMETRY=off
export GOTOOLCHAIN=local
export PYTHONPYCACHEPREFIX="$PWD/.release-work/python-cache"
export XDG_CACHE_HOME="$PWD/.release-work/cache"
mkdir -p "$GRADLE_USER_HOME" "$TMPDIR" "$GOCACHE" "$GOMODCACHE" "$GOPATH" "$PYTHONPYCACHEPREFIX" "$XDG_CACHE_HOME"
