#!/bin/bash
# Roda o Gradle do app DENTRO da imagem do step e imprime, no log do Woodpecker,
# a prova de onde rodou e do que rodou (ADR docs/adr/0006, revisão de 2026-12-03).
#
#   check        ./gradlew check, na imagem uncle-bob-dev. Falha se o XML de
#                ResultConsumerEmbeddedTest, ResultConsumerLostOffsetTest ou
#                KafkaResultPublisherTest aparecer na suíte test
#                (Kafka embutido ficou no kafkaTest).
#   kafka        confere que o check NÃO inclui kafkaTest e roda
#                :order:kafkaTest, :customers:kafkaTest, :products:kafkaTest e :pricing:kafkaTest
#                (Kafka embutido, sem Postgres), na uncle-bob-dev
#   integration  confere que o check NÃO inclui integrationTest e roda
#                :order:integrationTest, :customers:integrationTest, :products:integrationTest e :pricing:integrationTest
#                (PostgreSQL embutido), na uncle-bob-qa
#
# Fica em arquivo, fora do YAML, porque o Woodpecker troca a sintaxe
# cifrão-e-chaves antes de rodar o step e este script usa essa sintaxe de shell.
#
# Sem --offline, de propósito: o cache de dependências vem da imagem, mas se o PR
# mudou dependência e a imagem ficou defasada, o Gradle baixa só o que falta. A
# linha "downloads" no fim diz quantos artefatos o run baixou (0 = o cache da
# imagem cobriu tudo).
#
# Memória: o teto é o do step (requests 2560Mi, limit 3Gi), como no check.yaml
# anterior. Daemon -Xmx512m, 1 worker, Kotlin in-process, e o init script
# gradle/ci-memory.init.gradle.kts (um fork de teste só).
set -euo pipefail

modo="${1:?uso: gradle-in-image.sh check|kafka|integration}"

echo "== Onde este step roda =="
echo "usuario:          $(id -un) (uid $(id -u))"
echo "sistema:          $(. /etc/os-release && echo "$PRETTY_NAME")"
echo "java:             $(java -version 2>&1 | grep -m1 ' version ' || echo desconhecido)"
echo "GRADLE_USER_HOME: ${GRADLE_USER_HOME:-vazio}"
echo "gradle no cache:  $(ls "${GRADLE_USER_HOME:-/nonexistent}/wrapper/dists" 2>/dev/null | tr '\n' ' ')"
echo "cache (tamanho):  $(du -sh "${GRADLE_USER_HOME:-/nonexistent}" 2>/dev/null | cut -f1)"
echo "psql:             $(command -v psql >/dev/null 2>&1 && psql --version || echo ausente)"
echo "imagem do step:   ${STEP_IMAGE:-não informada}"
echo "modo:             $modo"
echo

onde="uid $(id -u), $(. /etc/os-release && echo "$PRETTY_NAME"), imagem ${STEP_IMAGE:-não informada}"

cd app
args=(--no-daemon --max-workers=1 --console=plain
  -Dkotlin.compiler.execution.strategy=in-process
  "-Dorg.gradle.jvmargs=-Xmx512m -Dfile.encoding=UTF-8"
  --init-script gradle/ci-memory.init.gradle.kts)
log="$(mktemp)"
rc=0

# Soma um atributo (tests, failures, errors, skipped) dos <testsuite> dos XMLs.
soma() {
  local atributo="$1"
  shift
  grep -h '<testsuite ' "$@" | grep -o " $atributo=\"[0-9]*\"" | grep -o '[0-9]*' | awk '{s+=$1} END{print s+0}'
}

# Imprime os totais dos XMLs em $1 (padrão do find -path). Define as variáveis
# t_tests, t_falhas, t_erros, t_ignorados e xmls (lista de arquivos).
totais() {
  mapfile -t xmls < <(find . -path "$1" -name 'TEST-*.xml' 2>/dev/null | sort)
  if [ "${#xmls[@]}" -eq 0 ]; then
    t_tests=0 t_falhas=0 t_erros=0 t_ignorados=0
    echo "nenhum XML de teste em $1"
    return 0
  fi
  t_tests="$(soma tests "${xmls[@]}")"
  t_falhas="$(soma failures "${xmls[@]}")"
  t_erros="$(soma errors "${xmls[@]}")"
  t_ignorados="$(soma skipped "${xmls[@]}")"
  echo "testes=$t_tests falhas=$t_falhas erros=$t_erros ignorados=$t_ignorados (${#xmls[@]} classes)"
}

baixados() {
  grep -c '^Download ' "$log" || true
}

# Classes do Kafka embutido. O XML delas no check ou no integrationTest falha o step.
kafka_classes='ResultConsumerEmbeddedTest|ResultConsumerLostOffsetTest|KafkaResultPublisherTest'

case "$modo" in
  check)
    echo "== ./gradlew check =="
    ./gradlew check "${args[@]}" 2>&1 | tee "$log" || rc=$?
    echo
    echo "== Totais do check (app/*/build/test-results/test) =="
    totais '*/build/test-results/test/*'
    kafka_xml=""
    if [ "${#xmls[@]}" -gt 0 ]; then
      kafka_xml="$(printf '%s\n' "${xmls[@]}" | grep -E "$kafka_classes" || true)"
    fi
    if [ -n "$kafka_xml" ]; then
      echo "XML de classe de Kafka embutido no check:"
      printf '%s\n' "$kafka_xml"
      echo "RESULTADO: FALHA - check rodou classe de Kafka embutido (gradle saiu com $rc)"
      exit 1
    fi
    if [ "$rc" -eq 0 ] && [ "$t_tests" -gt 0 ] && [ "$t_falhas" -eq 0 ] && [ "$t_erros" -eq 0 ]; then
      echo "RESULTADO: OK - check ($onde): testes=$t_tests falhas=$t_falhas erros=$t_erros ignorados=$t_ignorados, downloads=$(baixados)"
      exit 0
    fi
    echo "RESULTADO: FALHA - check (gradle saiu com $rc, testes=$t_tests falhas=$t_falhas erros=$t_erros)"
    exit 1
    ;;

  kafka)
    echo "== O check inclui kafkaTest? (precisa ser 0) =="
    if ! saida="$(./gradlew check --dry-run "${args[@]}" 2>&1)"; then
      printf '%s\n' "$saida" | tail -n 20
      echo "RESULTADO: FALHA - o dry-run do check não rodou"
      exit 1
    fi
    n="$(printf '%s\n' "$saida" | grep -c kafkaTest || true)"
    echo "./gradlew check --dry-run | grep -c kafkaTest = $n"
    if [ "$n" != "0" ]; then
      echo "RESULTADO: FALHA - kafkaTest apareceu no check ($n linhas)"
      exit 1
    fi
    echo
    echo "== ./gradlew :order:kafkaTest :customers:kafkaTest :products:kafkaTest :pricing:kafkaTest =="
    ./gradlew :order:kafkaTest :customers:kafkaTest :products:kafkaTest :pricing:kafkaTest "${args[@]}" 2>&1 | tee "$log" || rc=$?
    echo
    echo "== Totais do kafkaTest (app/*/build/test-results/kafkaTest) =="
    totais '*/build/test-results/kafkaTest/*'
    emb="$(printf '%s\n' "${xmls[@]}" | grep -E "$kafka_classes" || true)"
    pg="$(printf '%s\n' "${xmls[@]}" | grep 'PostgresVersionTest' || true)"
    if [ -n "$pg" ]; then
      echo "RESULTADO: FALHA - PostgresVersionTest rodou no kafkaTest"
      exit 1
    fi
    classes="$(printf '%s\n' "$emb" | grep -c . || true)"
    echo "classes de Kafka embutido com XML: $classes (esperado 5)"
    echo "postgres sobrando: $(pgrep -u "$(id -u)" -x postgres | wc -l) processo(s) (esperado 0)"
    if [ "$rc" -eq 0 ] && [ "$classes" -eq 5 ] && [ "$t_tests" -gt 0 ] && [ "$t_falhas" -eq 0 ] && [ "$t_erros" -eq 0 ]; then
      echo "RESULTADO: OK - kafkaTest sem Postgres ($onde): testes=$t_tests falhas=$t_falhas erros=$t_erros ignorados=$t_ignorados, downloads=$(baixados)"
      exit 0
    fi
    echo "RESULTADO: FALHA - kafkaTest (gradle saiu com $rc, classes=$classes, testes=$t_tests falhas=$t_falhas erros=$t_erros)"
    exit 1
    ;;

  integration)
    echo "== O check inclui integrationTest? (precisa ser 0) =="
    if ! saida="$(./gradlew check --dry-run "${args[@]}" 2>&1)"; then
      printf '%s\n' "$saida" | tail -n 20
      echo "RESULTADO: FALHA - o dry-run do check não rodou"
      exit 1
    fi
    n="$(printf '%s\n' "$saida" | grep -c integrationTest || true)"
    echo "./gradlew check --dry-run | grep -c integrationTest = $n"
    if [ "$n" != "0" ]; then
      echo "RESULTADO: FALHA - integrationTest apareceu no check ($n linhas)"
      exit 1
    fi
    echo
    echo "== ./gradlew :order:integrationTest :customers:integrationTest :products:integrationTest :pricing:integrationTest =="
    ./gradlew :order:integrationTest :customers:integrationTest :products:integrationTest :pricing:integrationTest "${args[@]}" 2>&1 | tee "$log" || rc=$?
    echo
    echo "== Totais do integrationTest (app/*/build/test-results/integrationTest) =="
    totais '*/build/test-results/integrationTest/*'
    kafka_xml=""
    if [ "${#xmls[@]}" -gt 0 ]; then
      kafka_xml="$(printf '%s\n' "${xmls[@]}" | grep -E "$kafka_classes" || true)"
    fi
    if [ -n "$kafka_xml" ]; then
      echo "XML de classe de Kafka embutido no integrationTest:"
      printf '%s\n' "$kafka_xml"
      echo "RESULTADO: FALHA - integrationTest rodou classe de Kafka embutido"
      exit 1
    fi

    versao="$(printf '%s\n' "${xmls[@]}" | grep 'PostgresVersionTest' || true)"
    pg_ok=0
    if [ -n "$versao" ]; then
      v_tests="$(soma tests "$versao")"
      v_falhas="$(soma failures "$versao")"
      v_erros="$(soma errors "$versao")"
      v_ign="$(soma skipped "$versao")"
      echo "PostgresVersionTest: testes=$v_tests falhas=$v_falhas erros=$v_erros ignorados=$v_ign (o teste exige que SELECT version() comece com PostgreSQL 18.7)"
      if [ "$v_tests" -ge 1 ] && [ "$v_falhas" -eq 0 ] && [ "$v_erros" -eq 0 ] && [ "$v_ign" -eq 0 ]; then
        pg_ok=1
      fi
    else
      echo "PostgresVersionTest: sem XML, o teste não rodou"
    fi
    if [ "${#xmls[@]}" -gt 0 ]; then
      echo "Flyway: $(grep -h -o -m1 'Database: jdbc:postgresql[^)]*)' "${xmls[@]}" 2>/dev/null | head -n 1 || true)"
    fi
    echo "postgres sobrando: $(pgrep -u "$(id -u)" -x postgres | wc -l) processo(s) (esperado 0)"

    if [ "$rc" -eq 0 ] && [ "$pg_ok" -eq 1 ] && [ "$t_tests" -gt 0 ] && [ "$t_falhas" -eq 0 ] && [ "$t_erros" -eq 0 ]; then
      echo "RESULTADO: OK - integrationTest em PostgreSQL 18.7 ($onde): testes=$t_tests falhas=$t_falhas erros=$t_erros ignorados=$t_ignorados, downloads=$(baixados)"
      exit 0
    fi
    echo "RESULTADO: FALHA - integrationTest (gradle saiu com $rc, PostgresVersionTest ok=$pg_ok, testes=$t_tests falhas=$t_falhas erros=$t_erros)"
    exit 1
    ;;

  *)
    echo "modo desconhecido: $modo (use check, kafka ou integration)" >&2
    exit 2
    ;;
esac
