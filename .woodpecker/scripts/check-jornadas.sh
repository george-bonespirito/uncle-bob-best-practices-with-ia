#!/bin/sh
# Dois sensores baratos das regras de app/docs/jornadas.md. Não roda Gradle.
#
# 1. Teste desligado em silêncio. @Disabled, @Ignore e Assumptions saem como
#    "ignorado", e o step check termina em RESULTADO: OK com eles. O backlog
#    legítimo é a tag @pending do Gherkin, que não passa por aqui.
# 2. Catálogo apontando para arquivo que não existe. Todo caminho entre crases
#    que termina em .kt ou .feature tem de existir a partir de app/.
#
# Uso: check-jornadas.sh [raiz do repositório]
set -eu

raiz="${1:-.}"
app="$raiz/app"
catalogo="$app/docs/jornadas.md"
falhas=0

[ -f "$catalogo" ] || {
  echo "RESULTADO: FALHA - não achei $catalogo"
  exit 1
}

fontes="$(find "$app" -path '*/src/test/*' -name '*.kt')"
[ -n "$fontes" ] || {
  echo "RESULTADO: FALHA - não achei teste Kotlin em $app"
  exit 1
}

echo "== Teste desligado fora do @pending (precisa ser 0) =="
padrao='@(Disabled|Ignore|EnabledIf|EnabledOn|EnabledFor)|(assume|Assume|Assumptions\.)(True|False|That|assum|ingThat)'
desligados="$(printf '%s\n' "$fontes" | tr '\n' '\0' | xargs -0 grep -nE "$padrao" /dev/null || true)"
if [ -n "$desligados" ]; then
  printf '%s\n' "$desligados"
  falhas=1
else
  echo "nenhum em $(printf '%s\n' "$fontes" | wc -l | tr -d ' ') arquivos"
fi

echo "== Arquivos citados em app/docs/jornadas.md =="
citados="$(grep -oE '`[^` ]+\.(kt|feature)`' "$catalogo" | tr -d '`' | sort -u)"
[ -n "$citados" ] || {
  echo "RESULTADO: FALHA - o catálogo não cita teste nenhum"
  exit 1
}
for arquivo in $citados; do
  if [ ! -f "$app/$arquivo" ]; then
    echo "não existe: app/$arquivo"
    falhas=1
  fi
done
echo "$(printf '%s\n' "$citados" | wc -l | tr -d ' ') arquivos conferidos"

if [ "$falhas" -ne 0 ]; then
  echo "RESULTADO: FALHA - jornadas"
  exit 1
fi
echo "RESULTADO: OK - jornadas"
