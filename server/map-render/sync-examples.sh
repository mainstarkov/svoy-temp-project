#!/bin/sh
set -eu
cd "$(dirname "$0")"
source_dir=../../apps/android-common/app/src/main/assets/winter
mkdir -p public/winter
cp "$source_dir"/face-*.webp public/winter/
{
    printf 'const winterCoaches = (() => {\n  const data = '
    cat "$source_dir"/profiles.json
    printf '  return () => Date.now() < Date.parse(data.until) ? data.profiles : [];\n})();\n'
} > public/winter/coaches.js
