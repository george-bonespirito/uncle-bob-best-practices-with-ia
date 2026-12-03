#!/bin/sh
# Imprime o digest que a tag móvel `main` das imagens uncle-bob-dev e uncle-bob-qa
# resolve AGORA no GHCR, e qual tag de SHA tem o mesmo digest. É a prova, no log do
# PR, de qual imagem os steps check e integration-test vão puxar (`pull: true`).
# Leitura anônima: os pacotes são públicos. Sem credencial.
# Pode haver uma corrida mínima se um push da main mover `main` entre este step e o
# pull do step seguinte; o log mostra a hora da leitura.
# Em arquivo, fora do YAML, porque o Woodpecker troca a sintaxe cifrão-e-chaves
# antes de rodar o step.
set -eu

: "${IMAGE_OWNER:?IMAGE_OWNER vazio}"
reg=https://ghcr.io
aceita='application/vnd.oci.image.index.v1+json,application/vnd.oci.image.manifest.v1+json,application/vnd.docker.distribution.manifest.list.v2+json,application/vnd.docker.distribution.manifest.v2+json'

command -v curl >/dev/null 2>&1 && command -v jq >/dev/null 2>&1 || apk add --no-cache -q curl jq >/dev/null

echo "== Digest que a tag main resolve ($(date -u +%FT%TZ)) =="
falhou=0
for img in uncle-bob-dev uncle-bob-qa; do
  tok="$(curl -sf "$reg/token?service=ghcr.io&scope=repository:$IMAGE_OWNER/$img:pull" | jq -r .token || true)"
  digest_de() {
    curl -sfI -H "Authorization: Bearer $tok" -H "Accept: $aceita" "$reg/v2/$IMAGE_OWNER/$img/manifests/$1" |
      tr -d '\r' | awk 'tolower($1)=="docker-content-digest:"{print $2}'
  }
  main="$(digest_de main || true)"
  if [ -z "$main" ]; then
    echo "$img:main -> NÃO RESOLVEU"
    falhou=1
    continue
  fi
  igual=""
  for tag in $(curl -sf -H "Authorization: Bearer $tok" "$reg/v2/$IMAGE_OWNER/$img/tags/list" | jq -r '.tags[]?' | grep -E '^[0-9a-f]{40}$' || true); do
    if [ "$(digest_de "$tag" || true)" = "$main" ]; then igual="$igual $tag"; fi
  done
  echo "$img:main -> $main (mesmo digest da tag do SHA:${igual:- nenhuma})"
done

if [ "$falhou" -ne 0 ]; then
  echo "RESULTADO: FALHA - a tag main não resolveu; os steps seguintes não teriam o que puxar"
  exit 1
fi
echo "RESULTADO: OK - a tag main resolveu nas duas imagens"
