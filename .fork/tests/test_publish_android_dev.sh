#!/usr/bin/env bash
# Exercise real branch and tag updates against a disposable local remote.
set -euo pipefail

src=$(git rev-parse --show-toplevel)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
cd "$tmp"
git init -q --bare origin.git
git init -q -b main work
cd work
git remote add origin "$tmp/origin.git"
git -c user.name=test -c user.email=test@example.com commit -qm initial --allow-empty
git push -q origin main HEAD:refs/tags/dev-test
export GITHUB_SHA=$(git rev-parse HEAD)
export GITHUB_REPOSITORY=MrTeeett/Unigram-android GITHUB_REF=refs/heads/main
export GITHUB_SERVER_URL=https://github.com GITHUB_RUN_ID=123 GITHUB_RUN_ATTEMPT=1
export PATH="$PWD/bin:$PATH"
mkdir -p bin .fork/tools dist
cp "$src/.fork/tools/package_update.py" .fork/tools/
for abi in '' -arm64-v8a -armeabi-v7a -x86 -x86_64; do
    echo "$abi" > "dist/Unigram$abi.apk"
done
printf '#!/bin/sh\nexit 0\n' > bin/apksigner
cat > bin/aapt <<'MOCK'
#!/bin/sh
echo "package: name='org.unigram.messenger' versionCode='$TEST_BUILD' versionName='13.5.0'"
MOCK
cat > bin/gh <<'MOCK'
#!/bin/bash
set -eu
echo "$*" >> calls
case "$*" in
    "release create dev "*) git push -q origin HEAD:refs/tags/dev ;;
    "api repos/$GITHUB_REPOSITORY/releases/tags/dev")
        echo '{"prerelease":true,"body":"<!-- unigram-dev-release -->","assets":[{"id":42,"name":"Unigram-123-1.apk"},{"id":43,"name":"other.txt"}]}' ;;
    "release upload dev "*|"release edit dev "*|"api --method DELETE repos/$GITHUB_REPOSITORY/releases/assets/42") ;;
    *) exit 99 ;;
esac
MOCK
chmod +x bin/*
script="$src/.fork/tools/publish_android_dev.sh"
export TEST_BUILD=74959
bash "$script" --check
test ! -e calls
bash "$script" --publish
feed=updates/org.unigram.messenger.json
first=$(git --git-dir=../origin.git rev-parse refs/heads/dev)
test "$first" = "$(git --git-dir=../origin.git rev-parse refs/tags/dev)"
git show "$first:$feed" | jq -e '.build == 74959 and .file == "Unigram-123-1.apk" and .channel == "dev"'
test "$(git --git-dir=../origin.git rev-parse refs/tags/dev-test)" = "$GITHUB_SHA"
export TEST_BUILD=74969 GITHUB_RUN_ID=124
bash "$script" --publish
second=$(git --git-dir=../origin.git rev-parse refs/heads/dev)
test "$second" = "$(git --git-dir=../origin.git rev-parse refs/tags/dev)"
git show "$second:$feed" | jq -e '.build == 74969 and .file == "Unigram-124-1.apk"'
grep -q 'DELETE .*/assets/42' calls
TEST_BUILD=74959 bash "$script" --publish
test "$second" = "$(git --git-dir=../origin.git rev-parse refs/heads/dev)"
test "$(git --git-dir=../origin.git rev-parse refs/heads/main)" = "$GITHUB_SHA"
test "$(grep -c '^release upload' calls)" = 1
echo 'PASS: dev publication, update, rollback protection and unrelated tag preservation'
