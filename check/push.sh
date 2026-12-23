#!/bin/bash
# 점검 결과(out/)를 결과 브랜치에 올린다
mkdir -p out && cd out && echo "$GITHUB_SHA" > sha.txt && git init -q && git add . \
 && git -c user.name=ci -c user.email=ci@users.noreply.github.com commit -qm "check $GITHUB_SHA" \
 && git push -qf "https://x-access-token:${GH_TOKEN}@github.com/${GITHUB_REPOSITORY}.git" HEAD:$1
