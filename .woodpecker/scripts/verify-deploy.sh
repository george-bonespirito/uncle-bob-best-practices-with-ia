#!/bin/sh
# Copiado de bonespirito-cluster-k3s-infra, docs/woodpecker/verify-deploy.sh
# (infra 919fa9a), entregue no devops.infra-000110. Só estas linhas de origem
# foram acrescentadas; o resto é igual. Mudança de comportamento vai pelo
# devops.infra, não aqui.
# Verificacao pos-deploy do ms-order (ADR-038). Roda no step verify-deploy do
# uncle-bob, imagem alpine, com o ServiceAccount deploy-verify (so le a
# Application ms-order e o Deployment ms-order). Sem kubectl: fala com a API do
# Kubernetes por curl, com o token do proprio SA.
#
# Entrada: DIGEST (sha256:...) da imagem recem-publicada. Saida no log, uma
# linha RESULTADO no fim. Com replicas 0, reporta "aplicado, sem replica" e
# sai 0. Timeout: VERIFY_TIMEOUT segundos (padrao 900).
set -eu
apk add --no-cache -q curl jq >/dev/null
: "${DIGEST:?DIGEST vazio}"
SA=/var/run/secrets/kubernetes.io/serviceaccount
API=https://kubernetes.default.svc
k() { curl -sf --cacert "$SA/ca.crt" -H "Authorization: Bearer $(cat "$SA/token")" "$API$1"; }
# Pede ao ArgoCD que releia o Git agora, em vez de esperar o polling.
refresh() { curl -sf -o /dev/null --cacert "$SA/ca.crt" -H "Authorization: Bearer $(cat "$SA/token")" \
  -X PATCH -H 'Content-Type: application/merge-patch+json' \
  -d '{"metadata":{"annotations":{"argocd.argoproj.io/refresh":"normal"}}}' "$API$APP" || true; }
APP=/apis/argoproj.io/v1alpha1/namespaces/argocd/applications/ms-order
DEP=/apis/apps/v1/namespaces/default/deployments/ms-order
fim=$(( $(date +%s) + ${VERIFY_TIMEOUT:-900} ))
while :; do
  img=$(k "$DEP" | jq -r '.spec.template.spec.containers[0].image')
  st=$(k "$APP" | jq -r '"\(.status.sync.status)/\(.status.health.status)"')
  echo "$(date -u +%T) imagem=${img##*@} argocd=$st"
  case "$img" in *"@$DIGEST") [ "$st" = "Synced/Healthy" ] && break ;; esac
  refresh
  [ "$(date +%s)" -lt "$fim" ] || { echo "RESULTADO: FALHA - digest $DIGEST nao chegou ao Deployment com Synced/Healthy em ${VERIFY_TIMEOUT:-900}s"; exit 1; }
  sleep 20
done
while :; do
  d=$(k "$DEP")
  want=$(echo "$d" | jq -r '.spec.replicas // 1')
  gen=$(echo "$d" | jq -r '.metadata.generation'); obs=$(echo "$d" | jq -r '.status.observedGeneration // 0')
  upd=$(echo "$d" | jq -r '.status.updatedReplicas // 0'); rdy=$(echo "$d" | jq -r '.status.readyReplicas // 0')
  if [ "$want" = 0 ]; then echo "RESULTADO: OK - aplicado, sem replica (replicas 0). Digest $DIGEST no Deployment, ArgoCD Synced/Healthy."; exit 0; fi
  [ "$obs" -ge "$gen" ] && [ "$upd" = "$want" ] && [ "$rdy" = "$want" ] && break
  [ "$(date +%s)" -lt "$fim" ] || { echo "RESULTADO: FALHA - rollout nao concluiu (prontas $rdy de $want)"; exit 1; }
  echo "$(date -u +%T) rollout: prontas $rdy de $want"; sleep 10
done
code=$(curl -s -o /dev/null -w '%{http_code}' --max-time 10 http://ms-order.default.svc:8080/ || true)
case "$code" in 000) echo "RESULTADO: FALHA - porta 8080 sem resposta"; exit 1 ;; esac
echo "RESULTADO: OK - digest $DIGEST, Synced/Healthy, $rdy de $want prontas, porta 8080 respondeu HTTP $code"
