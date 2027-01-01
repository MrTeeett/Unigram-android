#!/usr/bin/env bash
set -euo pipefail

[[ $# == 1 && ( $1 == --check || $1 == --publish ) ]]
dir=$(mktemp -d ./dev-apks.XXXXXXXX)
trap 'rm -rf "$dir"' EXIT
suffix="$GITHUB_RUN_ID-$GITHUB_RUN_ATTEMPT"
for abi in '' -arm64-v8a -armeabi-v7a -x86 -x86_64; do
    apk="Unigram$abi"
    test -s "dist/$apk.apk"
    ln "dist/$apk.apk" "$dir/$apk-$suffix.apk"
done
(cd "$dir" && sha256sum -- *.apk > "SHA256SUMS-$suffix.txt")
python3 -B .fork/tools/package_update.py "$dir/Unigram-$suffix.apk" --channel dev
manifest=org.unigram.messenger.json
build=$(jq -er '.build' "$dir/$manifest")
version=$(jq -er '.version' "$dir/$manifest")
[[ $1 == --publish ]] || exit 0

[[ $GITHUB_REPOSITORY == MrTeeett/Unigram-android && $GITHUB_REF == refs/heads/main ]]
[[ $(git rev-parse HEAD) == "$GITHUB_SHA" ]]
refs=$(git ls-remote --refs origin refs/heads/main refs/heads/dev refs/tags/dev refs/tags/dev-test)
remote_ref_sha() { awk -v ref="refs/$1" '$2 == ref {print $1}' <<< "$refs"; }
if [[ $(remote_ref_sha heads/main) != "$GITHUB_SHA" ]]; then
    echo "Skipping an outdated build of main."
    exit 0
fi

api="repos/$GITHUB_REPOSITORY"
url="$GITHUB_SERVER_URL/$GITHUB_REPOSITORY"
marker='<!-- unigram-dev-release -->'
cat > "$dir/notes.md" <<EOF
$marker
[Source]($url/commit/$GITHUB_SHA) · [Build and verification]($url/actions/runs/$GITHUB_RUN_ID)

**Test builds only.** These APKs use a publicly available test signing key.
Use [the universal APK]($url/releases/download/dev/Unigram-$suffix.apk) if unsure which architecture to choose.
EOF

old=$(remote_ref_sha heads/dev)
tag=$(remote_ref_sha tags/dev)
parents=(-p "$GITHUB_SHA")
assets=("$dir"/*.apk "$dir"/*.txt)
options=(--title "Unigram dev $version ($build)" --prerelease --latest=false --notes-file "$dir/notes.md")
if [[ -n $old || -n $tag ]]; then
    [[ -n $tag && ( $old == "$tag" || ( -z $old && $tag == "$GITHUB_SHA" ) ) ]]
    gh api "$api/releases/tags/dev" > "$dir/previous.json"
    jq -e --arg marker "$marker" '.prerelease and (.immutable != true) and (.body | contains($marker))' \
        "$dir/previous.json" >/dev/null
    if [[ -n $old ]]; then
        git fetch --no-tags --depth=1 origin refs/heads/dev
        [[ $(git rev-parse FETCH_HEAD) == "$old" ]]
        previous=$(git show "$old:updates/$manifest" | jq -er '.build')
        if (( previous >= build )); then
            echo "Keeping the published build $previous."
            exit 0
        fi
        parents+=(-p "$old")
    fi
    gh release upload dev "${assets[@]}"
else
    gh release create dev "${assets[@]}" --target "$GITHUB_SHA" "${options[@]}"
    tag=$GITHUB_SHA
fi

# Keep the raw dev URL unambiguous when the branch and tag share a name.
mkdir -p updates
cp "$dir/$manifest" "updates/$manifest"
git add -f -- "updates/$manifest"
commit=$(git -c user.name='github-actions[bot]' -c user.email='41898282+github-actions[bot]@users.noreply.github.com' \
    commit-tree "$(git write-tree)" "${parents[@]}" -m "Publish Unigram Android dev build $build")
git push --atomic --force-with-lease="refs/tags/dev:$tag" origin \
    "$commit:refs/heads/dev" "$commit:refs/tags/dev"
if [[ -s "$dir/previous.json" ]]; then
    gh release edit dev "${options[@]}"
    jq -r '.assets[] | select(.name | test("^(Unigram(-arm64-v8a|-armeabi-v7a|-x86|-x86_64)?-[0-9]+-[0-9]+[.]apk|SHA256SUMS-[0-9]+-[0-9]+[.]txt)$")) | .id' \
        "$dir/previous.json" | while read -r id; do
            gh api --method DELETE "$api/releases/assets/$id"
        done
fi

# Retire only the original November test release, never a reused test tag.
legacy=37d3873d922a3a1c14a30aa3881509be1066c92b
if [[ $(remote_ref_sha tags/dev-test) == "$legacy" ]]; then
    [[ $(gh api "$api/releases/tags/dev-test" --jq .id) == 453190392 ]]
    gh api --method DELETE "$api/releases/453190392"
    git push --force-with-lease="refs/tags/dev-test:$legacy" origin :refs/tags/dev-test
fi
