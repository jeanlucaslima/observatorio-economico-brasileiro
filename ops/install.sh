#!/bin/bash
# Builds this commit and makes it the current release. Earlier releases stay, to go back to.
. "$(dirname "$0")/lib.sh"

cd "$(dirname "$0")/.."
[ -z "$(git status --porcelain)" ] || die "Commit or discard the changes in the working tree first"
commit=$(git rev-parse --short=12 HEAD)
release="$OBSERVATORIO_ROOT/app/$commit"
if [ ! -d "$release" ]; then
    ./gradlew --quiet installDist
    mkdir -p "$OBSERVATORIO_ROOT/app"
    rm -rf "$release.partial"
    cp -R build/install/observatorio-economico-brasil "$release.partial"
    cp -R ops "$release.partial/ops"
    mv "$release.partial" "$release"
fi
ln -sfn "$commit" "$OBSERVATORIO_ROOT/app/current"
echo "Release $commit is current in $OBSERVATORIO_ROOT/app. Now run: ops/observatorio.sh migrate"
