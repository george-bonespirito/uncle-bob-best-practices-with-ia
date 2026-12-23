#!/bin/sh
# Uma leitura da tag do SHA de uncle-bob-dev e uncle-bob-qa. Sem espera e sem
# escrita. Se a tag não existe, o prove para aqui, com mensagem, antes de o
# prove-contract tentar puxar a imagem. A tag main não é movida.
# Sem poll: um poll com teto cairia no relógio de 90 min do workflow (o #120).
# Leitura anônima: os pacotes são públicos. Sem credencial.
# Em arquivo, fora do YAML, porque o Woodpecker troca a sintaxe cifrão-e-chaves
# antes de rodar o step.
set -eu

: "${CI_COMMIT_SHA:?CI_COMMIT_SHA vazio}"
: "${GHCR_OWNER:?GHCR_OWNER vazio}"

reg=https://ghcr.io
aceita='application/vnd.oci.image.index.v1+json,application/vnd.oci.image.manifest.v1+json,application/vnd.docker.distribution.manifest.list.v2+json,application/vnd.docker.distribution.manifest.v2+json'

command -v curl >/dev/null 2>&1 && command -v jq >/dev/null 2>&1 || apk add --no-cache -q curl jq >/dev/null

falhou=0
for img in uncle-bob-dev uncle-bob-qa; do
  tok="$(curl -sf "$reg/token?service=ghcr.io&scope=repository:$GHCR_OWNER/$img:pull" | jq -r .token || true)"
  if [ -z "$tok" ] || [ "$tok" = null ]; then
    echo "RESULTADO: FALHA - sem token anônimo do registry para $img. A tag main não foi movida."
    exit 1
  fi
  code="$(curl -s -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $tok" -H "Accept: $aceita" \
    "$reg/v2/$GHCR_OWNER/$img/manifests/$CI_COMMIT_SHA" || true)"
  if [ "$code" != 200 ]; then
    echo "RESULTADO: FALHA - a tag $CI_COMMIT_SHA de $img não existe (HTTP $code). O prove para aqui. A tag main não foi movida."
    falhou=1
  else
    echo "$img:$CI_COMMIT_SHA existe"
  fi
done

if [ "$falhou" -ne 0 ]; then
  exit 1
fi
echo "RESULTADO: OK - as duas tags do SHA existem"
