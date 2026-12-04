#!/bin/sh
# Passa a tag móvel `main` das imagens uncle-bob-dev e uncle-bob-qa para o digest
# da tag do SHA do commit, DEPOIS de o prove-contract (dev) e o prove-qa (qa)
# ficarem verdes. É o único lugar que move `main`: o build publica só a tag do SHA.
#
# Sem imagem nova nem Docker: fala com a API do registry (OCI Distribution) por
# curl. Lê o manifesto da tag do SHA e grava o mesmo manifesto sob a tag `main`.
# Os dois manifestos são lidos antes de qualquer gravação, para dev e qa não
# ficarem desencontradas por falha de leitura. Depois de gravar, lê `main` de
# volta e exige o mesmo digest.
#
# Entrada (env, do Woodpecker): CI_COMMIT_SHA, GHCR_OWNER, GHCR_USER, GHCR_TOKEN
# (os dois últimos vêm de from_secret). A credencial vai para o curl por stdin,
# nunca na linha de comando, e nada dela é impresso.
# DRY_RUN=1: só lê (token anônimo, sem escrita) e imprime o que gravaria.
# Em arquivo, fora do YAML, porque o Woodpecker troca a sintaxe cifrão-e-chaves
# antes de rodar o step.
set -eu

: "${CI_COMMIT_SHA:?CI_COMMIT_SHA vazio}"
: "${GHCR_OWNER:?GHCR_OWNER vazio}"
dry="${DRY_RUN:-0}"
if [ "$dry" != 1 ]; then
  : "${GHCR_USER:?GHCR_USER vazio}"
  : "${GHCR_TOKEN:?GHCR_TOKEN vazio}"
fi

reg=https://ghcr.io
aceita='application/vnd.oci.image.index.v1+json,application/vnd.oci.image.manifest.v1+json,application/vnd.docker.distribution.manifest.list.v2+json,application/vnd.docker.distribution.manifest.v2+json'
imagens="uncle-bob-dev uncle-bob-qa"
tmp="$(mktemp -d)"

command -v curl >/dev/null 2>&1 && command -v jq >/dev/null 2>&1 || apk add --no-cache -q curl jq >/dev/null

# Token do registry para a imagem $1. Escrita: usuário e PAT por stdin.
token() {
  if [ "$dry" = 1 ]; then
    curl -sf "$reg/token?service=ghcr.io&scope=repository:$GHCR_OWNER/$1:pull" | jq -r .token
  else
    printf 'user = "%s:%s"\n' "$GHCR_USER" "$GHCR_TOKEN" |
      curl -sf -K - "$reg/token?service=ghcr.io&scope=repository:$GHCR_OWNER/$1:pull,push" | jq -r .token
  fi
}

# Digest atual da tag $2 da imagem $1 (cabeçalho Docker-Content-Digest de um HEAD).
digest_de() {
  curl -sfI -H "Authorization: Bearer $(cat "$tmp/$1.tok")" -H "Accept: $aceita" \
    "$reg/v2/$GHCR_OWNER/$1/manifests/$2" | tr -d '\r' | awk 'tolower($1)=="docker-content-digest:"{print $2}'
}

echo "== Lendo os manifestos da tag do SHA ${CI_COMMIT_SHA} =="
for img in $imagens; do
  token "$img" > "$tmp/$img.tok"
  [ -s "$tmp/$img.tok" ] && [ "$(cat "$tmp/$img.tok")" != null ] || { echo "RESULTADO: FALHA - sem token do registry para $img"; exit 1; }
  curl -sf -D "$tmp/$img.hdr" -o "$tmp/$img.body" \
    -H "Authorization: Bearer $(cat "$tmp/$img.tok")" -H "Accept: $aceita" \
    "$reg/v2/$GHCR_OWNER/$img/manifests/$CI_COMMIT_SHA" || { echo "RESULTADO: FALHA - a tag $CI_COMMIT_SHA de $img não existe no registry"; exit 1; }
  tr -d '\r' < "$tmp/$img.hdr" | awk 'tolower($1)=="content-type:"{print $2}' > "$tmp/$img.ct"
  tr -d '\r' < "$tmp/$img.hdr" | awk 'tolower($1)=="docker-content-digest:"{print $2}' > "$tmp/$img.digest"
  [ -s "$tmp/$img.ct" ] && [ -s "$tmp/$img.digest" ] || { echo "RESULTADO: FALHA - resposta sem content-type ou digest para $img"; exit 1; }
  echo "$img:$CI_COMMIT_SHA -> $(cat "$tmp/$img.digest") ($(cat "$tmp/$img.ct"))"
done

if [ "$dry" = 1 ]; then
  echo "DRY_RUN=1: não gravei nada. Gravaria a tag main com os digests acima."
  for img in $imagens; do echo "$img:main hoje -> $(digest_de "$img" main || echo ausente)"; done
  exit 0
fi

echo
echo "== Gravando a tag main =="
for img in $imagens; do
  curl -sf -X PUT -H "Authorization: Bearer $(cat "$tmp/$img.tok")" -H "Content-Type: $(cat "$tmp/$img.ct")" \
    --data-binary @"$tmp/$img.body" "$reg/v2/$GHCR_OWNER/$img/manifests/main" -o /dev/null \
    || { echo "RESULTADO: FALHA - não consegui gravar $img:main (a tag não foi movida)"; exit 1; }
done

echo
echo "== Conferindo =="
falhou=0
for img in $imagens; do
  esperado="$(cat "$tmp/$img.digest")"
  atual="$(digest_de "$img" main || true)"
  echo "$img:main -> $atual (esperado $esperado)"
  [ "$atual" = "$esperado" ] || falhou=1
done
if [ "$falhou" -ne 0 ]; then
  echo "RESULTADO: FALHA - main não ficou com o digest da tag do SHA"
  exit 1
fi
echo "RESULTADO: OK - main aponta para o SHA $CI_COMMIT_SHA: dev $(cat "$tmp/uncle-bob-dev.digest"), qa $(cat "$tmp/uncle-bob-qa.digest")"
