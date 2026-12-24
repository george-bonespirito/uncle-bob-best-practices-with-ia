#!/bin/sh
# Compara o bloco path inteiro do images.yaml com o do prove.yaml.
# Include, exclude e o resto do bloco entram. Um exclude só no prove
# deixa o prove mais estreito: o images constrói, o prove não entra, e a
# tag main fica velha sem aviso. A ordem das linhas conta. A indentação
# da linha path não conta; a de dentro conta. Não constrói imagem e não
# fala com o registry.
set -eu

img="${1:-.woodpecker/images.yaml}"
prv="${2:-.woodpecker/prove.yaml}"

[ -f "$img" ] && [ -f "$prv" ] || {
  echo "RESULTADO: FALHA - não achei $img ou $prv"
  exit 1
}

# Um bloco path por linha. Cada linha interna, sem a indentação do path:,
# separada por tab. Exclude fica no bloco.
blocos() {
  awk '
    {
      is_path = ($0 ~ /^ *path: *$/)
      if (open && !is_path) {
        if ($0 ~ /^ *$/) next
        s = $0
        sub(/[^ ].*/, "", s)
        lead = length(s)
        if (lead <= base) {
          if (rec != "") print rec
          open = 0
          rec = ""
          next
        }
        line = substr($0, base + 1)
        sub(/ *$/, "", line)
        if (rec != "") rec = rec "\t"
        rec = rec line
        next
      }
    }
    /^ *path: *$/ {
      if (open && rec != "") print rec
      open = 1
      s = $0
      sub(/path:.*/, "", s)
      base = length(s)
      rec = ""
    }
    END { if (open && rec != "") print rec }
  ' "$1"
}

img_tmp="$(mktemp)"
prv_tmp="$(mktemp)"
trap 'rm -f "$img_tmp" "$prv_tmp"' EXIT
blocos "$img" > "$img_tmp"
blocos "$prv" > "$prv_tmp"

if [ ! -s "$img_tmp" ]; then
  echo "RESULTADO: FALHA - $img não tem filtro de caminho"
  exit 1
fi
if [ ! -s "$prv_tmp" ]; then
  echo "RESULTADO: FALHA - $prv não tem filtro de caminho. O images construiria e a tag main ficaria velha."
  exit 1
fi

primeiro="$(sed -n '1p' "$img_tmp")"
nimg="$(wc -l < "$img_tmp" | tr -d ' ')"
n=0
while IFS= read -r bloco; do
  n=$((n + 1))
  if [ "$bloco" != "$primeiro" ]; then
    echo "RESULTADO: FALHA - os filtros dentro de $img divergem entre si (bloco $n)"
    exit 1
  fi
done < "$img_tmp"

nprv=0
while IFS= read -r bloco; do
  nprv=$((nprv + 1))
  if [ "$bloco" != "$primeiro" ]; then
    echo "RESULTADO: FALHA - o bloco path do prove não é o do images. Se o prove fica mais estreito, o images constrói e a tag main fica velha sem o prove."
    echo "images:"
    printf '%s\n' "$primeiro" | tr '\t' '\n' | sed 's/^/  /'
    echo "prove:"
    printf '%s\n' "$bloco" | tr '\t' '\n' | sed 's/^/  /'
    exit 1
  fi
done < "$prv_tmp"

echo "RESULTADO: OK - os filtros de images e prove são iguais ($nimg bloco(s) no images, $nprv no prove)"
