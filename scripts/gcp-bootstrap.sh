#!/usr/bin/env bash
# One-time Google Cloud setup for Tatalance (Objective 1, drom-plans/tatalance-objectives.md).
#
# Run this yourself (drom) from a machine with `gcloud` signed in as the project owner:
#   gcloud auth login
#   bash scripts/gcp-bootstrap.sh --project <project-id> --billing <billing-account-id> [--region us-central1]
#
# It is idempotent: re-running skips what already exists. It creates:
#   - the project link to billing + a $1 budget alert (tripwire, not a cap)
#   - APIs: Cloud Run, Artifact Registry, Secret Manager, IAM Credentials, STS
#   - Artifact Registry Docker repo "tatalance" with a keep-last-3 cleanup policy
#   - Secret Manager secrets mongodb-uri-{prod,luciano,drom} (values are read from your terminal, never echoed)
#   - one runtime service account per env (can read only its own secret)
#   - one deploy service account + a Workload Identity Federation pool for GitHub Actions (keyless)
# At the end it prints the GitHub repo variables to set (gh variable set ...).
#
# Never commit the values you type here.
set -euo pipefail

REPO_SLUG="drompincen/tatalance"
REGION="us-central1"
PROJECT=""
BILLING=""
ENVS=(prod luciano drom)

while [[ $# -gt 0 ]]; do
  case "$1" in
    --project) PROJECT="$2"; shift 2 ;;
    --billing) BILLING="$2"; shift 2 ;;
    --region)  REGION="$2"; shift 2 ;;
    --repo)    REPO_SLUG="$2"; shift 2 ;;
    *) echo "unknown arg: $1" >&2; exit 2 ;;
  esac
done
[[ -n "$PROJECT" ]] || { echo "--project is required" >&2; exit 2; }

g() { gcloud --project "$PROJECT" "$@"; }
exists() { "$@" >/dev/null 2>&1; }

echo "== project $PROJECT"
exists gcloud projects describe "$PROJECT" || gcloud projects create "$PROJECT" --name="tatalance"
PROJECT_NUMBER=$(gcloud projects describe "$PROJECT" --format='value(projectNumber)')

if [[ -n "$BILLING" ]]; then
  gcloud billing projects link "$PROJECT" --billing-account "$BILLING"
  echo "== budget alert at \$1"
  if ! gcloud billing budgets list --billing-account "$BILLING" --format='value(displayName)' | grep -qx "tatalance-1usd"; then
    gcloud billing budgets create --billing-account "$BILLING" \
      --display-name "tatalance-1usd" --budget-amount 1USD \
      --filter-projects "projects/$PROJECT" \
      --threshold-rule percent=0.5 --threshold-rule percent=1.0
  fi
fi

echo "== APIs"
g services enable run.googleapis.com artifactregistry.googleapis.com secretmanager.googleapis.com \
  iamcredentials.googleapis.com sts.googleapis.com cloudresourcemanager.googleapis.com billingbudgets.googleapis.com

echo "== Artifact Registry"
if ! exists g artifacts repositories describe tatalance --location "$REGION"; then
  g artifacts repositories create tatalance --repository-format docker --location "$REGION" \
    --description "Tatalance images (one per branch service)"
fi
POLICY=$(mktemp)
cat > "$POLICY" <<'JSON'
[
  {"name": "keep-last-3", "action": {"type": "Keep"}, "mostRecentVersions": {"keepCount": 3}},
  {"name": "delete-older", "action": {"type": "Delete"}, "condition": {"tagState": "any", "olderThan": "1d"}}
]
JSON
g artifacts repositories set-cleanup-policies tatalance --location "$REGION" --policy "$POLICY" --no-dry-run
rm -f "$POLICY"

echo "== secrets + runtime service accounts"
for env in "${ENVS[@]}"; do
  secret="mongodb-uri-$env"
  sa="tatalance-run-$env"
  exists g iam service-accounts describe "$sa@$PROJECT.iam.gserviceaccount.com" || \
    g iam service-accounts create "$sa" --display-name "Tatalance $env runtime"
  if ! exists g secrets describe "$secret"; then
    g secrets create "$secret" --replication-policy automatic
    read -r -s -p "Existing Atlas URI for $env (mongodb+srv://...@tatalance-cluster.6mdixph.mongodb.net/tatalance-$env; blank = skip): " uri; echo
    [[ -n "$uri" ]] && printf '%s' "$uri" | g secrets versions add "$secret" --data-file=-
  fi
  g secrets add-iam-policy-binding "$secret" \
    --member "serviceAccount:$sa@$PROJECT.iam.gserviceaccount.com" \
    --role roles/secretmanager.secretAccessor >/dev/null
done

echo "== deploy service account"
DEPLOY_SA="tatalance-deployer@$PROJECT.iam.gserviceaccount.com"
exists g iam service-accounts describe "$DEPLOY_SA" || \
  g iam service-accounts create tatalance-deployer --display-name "GitHub Actions deployer"
for role in roles/run.admin roles/artifactregistry.writer; do
  gcloud projects add-iam-policy-binding "$PROJECT" --member "serviceAccount:$DEPLOY_SA" --role "$role" \
    --condition=None >/dev/null
done
for env in "${ENVS[@]}"; do
  g iam service-accounts add-iam-policy-binding "tatalance-run-$env@$PROJECT.iam.gserviceaccount.com" \
    --member "serviceAccount:$DEPLOY_SA" --role roles/iam.serviceAccountUser >/dev/null
done

echo "== Workload Identity Federation (GitHub OIDC, this repo only)"
POOL=github
exists g iam workload-identity-pools describe "$POOL" --location global || \
  g iam workload-identity-pools create "$POOL" --location global --display-name "GitHub Actions"
exists g iam workload-identity-pools providers describe github-oidc --location global --workload-identity-pool "$POOL" || \
  g iam workload-identity-pools providers create-oidc github-oidc --location global --workload-identity-pool "$POOL" \
    --issuer-uri "https://token.actions.githubusercontent.com" \
    --attribute-mapping "google.subject=assertion.sub,attribute.repository=assertion.repository,attribute.ref=assertion.ref" \
    --attribute-condition "assertion.repository == '$REPO_SLUG'"
g iam service-accounts add-iam-policy-binding "$DEPLOY_SA" \
  --role roles/iam.workloadIdentityUser \
  --member "principalSet://iam.googleapis.com/projects/$PROJECT_NUMBER/locations/global/workloadIdentityPools/$POOL/attribute.repository/$REPO_SLUG" \
  >/dev/null

PROVIDER="projects/$PROJECT_NUMBER/locations/global/workloadIdentityPools/$POOL/providers/github-oidc"
cat <<EOF

Done. Now set these GitHub repo variables (not secrets; none of them is sensitive):

  gh variable set GCP_PROJECT_ID   --repo $REPO_SLUG --body "$PROJECT"
  gh variable set GCP_REGION       --repo $REPO_SLUG --body "$REGION"
  gh variable set GCP_WIF_PROVIDER --repo $REPO_SLUG --body "$PROVIDER"
  gh variable set GCP_DEPLOY_SA    --repo $REPO_SLUG --body "$DEPLOY_SA"

Then push to prod, luciano or drom. Service URLs:
  gcloud run services list --project $PROJECT --region $REGION
EOF
