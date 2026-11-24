#!/usr/bin/env bash
# =============================================================================
# Configuración de AWS para el servicio documental (amazon_services_essenza)
# -----------------------------------------------------------------------------
# Lo ejecuta una PERSONA con su perfil de AWS CLI; la aplicación no lo usa.
# Cada paso respalda la configuración actual antes de cambiarla y CONSERVA lo que
# ya exista (statements de la bucket policy, reglas de lifecycle y de CORS ajenas).
#
# Uso:
#   BUCKET=essenza-docs REGION=us-east-1 ENTORNO=prod ./configurar-s3.sh verificar
#   BUCKET=... ./configurar-s3.sh plan
#   BUCKET=... ./configurar-s3.sh aplicar <paso>      (un paso)
#   BUCKET=... ./configurar-s3.sh aplicar todo        (todos los pasos configurados)
#   BUCKET=... ./configurar-s3.sh env                 (variables para el servicio)
#
# Pasos: acceso-publico | versionado | ciclo-vida | tls | kms | sns | cors | iam | solo-kms
#
# Variables:
#   BUCKET, REGION                  obligatorias
#   ENTORNO                         dev | qa | prod (nombres de alias y tópico). Default: dev
#   PREFIJO_PUBLICO                 prefijo servido público (imágenes de correo). Default: email/imagenes
#   KMS_ALIAS                       p. ej. alias/essenza-documentos-prod. Vacío = sin KMS (SSE-S3)
#   SNS_TOPIC                       nombre del tópico de eventos. Vacío = sin eventos
#   CORS_ORIGENES                   orígenes del navegador separados por coma. Vacío = sin CORS
#   ROLE_NAME                       rol IAM del servicio (EC2/ECS/EKS). Vacío = solo genera la política
#   RESPALDO_DIR                    carpeta de respaldos. Default: ./respaldo-<bucket>
# =============================================================================
set -euo pipefail

ACCION="${1:-verificar}"
PASO="${2:-}"
: "${BUCKET:?Define BUCKET}"
: "${REGION:?Define REGION}"
ENTORNO="${ENTORNO:-dev}"
PREFIJO_PUBLICO="${PREFIJO_PUBLICO:-email/imagenes}"
PREFIJO_PUBLICO="${PREFIJO_PUBLICO#/}"; PREFIJO_PUBLICO="${PREFIJO_PUBLICO%/}"
KMS_ALIAS="${KMS_ALIAS:-}"
SNS_TOPIC="${SNS_TOPIC:-}"
CORS_ORIGENES="${CORS_ORIGENES:-}"
ROLE_NAME="${ROLE_NAME:-}"
RESPALDO_DIR="${RESPALDO_DIR:-./respaldo-${BUCKET}}"
TS="$(date +%Y%m%d-%H%M%S)"

PY="$(command -v python3 || command -v python || true)"
[ -n "$PY" ] || { echo "Se necesita python3" >&2; exit 1; }
command -v aws >/dev/null || { echo "Se necesita AWS CLI v2" >&2; exit 1; }

s3api() { aws s3api --region "$REGION" "$@"; }
cuenta() { aws sts get-caller-identity --query Account --output text; }
respaldo() { mkdir -p "$RESPALDO_DIR"; cat > "$RESPALDO_DIR/$1-$TS.json"; echo "   respaldo: $RESPALDO_DIR/$1-$TS.json"; }

politica_actual() { s3api get-bucket-policy --bucket "$BUCKET" --query Policy --output text 2>/dev/null || echo ""; }
tiene_prefijo_publico() {
  politica_actual | "$PY" -c 'import json,sys
t=sys.stdin.read().strip()
p=json.loads(t) if t and t!="None" else {"Statement":[]}
print("si" if any(s.get("Effect")=="Allow" and s.get("Principal") in ("*",{"AWS":"*"}) for s in p.get("Statement",[])) else "no")'
}
kms_arn() {
  [ -n "$KMS_ALIAS" ] || { echo ""; return; }
  aws kms describe-key --region "$REGION" --key-id "$KMS_ALIAS" --query KeyMetadata.Arn --output text 2>/dev/null || echo ""
}
sns_arn() {
  [ -n "$SNS_TOPIC" ] || { echo ""; return; }
  echo "arn:aws:sns:${REGION}:$(cuenta):${SNS_TOPIC}"
}

# Reemplaza en la policy actual los statements con los Sid dados (conserva los demás).
fusionar_policy() {  # $1 = JSON con lista de statements nuevos
  ACTUAL="$(politica_actual)" NUEVOS="$1" "$PY" - <<'PYEOF'
import json, os
a = os.environ.get("ACTUAL", "").strip()
policy = json.loads(a) if a and a != "None" else {"Version": "2012-10-17", "Statement": []}
nuevos = json.loads(os.environ["NUEVOS"])
sids = {s["Sid"] for s in nuevos}
policy["Statement"] = [s for s in policy.get("Statement", []) if s.get("Sid") not in sids] + nuevos
print(json.dumps(policy))
PYEOF
}

# ----------------------------------------------------------------------------- verificar
verificar() {
  echo "== Cuenta: $(cuenta)  Región: $REGION  Bucket: $BUCKET  Entorno: $ENTORNO"
  echo "== Object Ownership:  $(s3api get-bucket-ownership-controls --bucket "$BUCKET" --query 'OwnershipControls.Rules[0].ObjectOwnership' --output text 2>/dev/null || echo SIN_CONFIGURAR)"
  echo "== Block Public Access:"; s3api get-public-access-block --bucket "$BUCKET" --output table 2>/dev/null || echo "   (sin configurar)"
  echo "== Prefijo público en la policy: $(tiene_prefijo_publico)"
  echo "== Versionado: $(s3api get-bucket-versioning --bucket "$BUCKET" --query Status --output text 2>/dev/null || echo Desactivado)"
  echo "== Cifrado por defecto:"; s3api get-bucket-encryption --bucket "$BUCKET" --query 'ServerSideEncryptionConfiguration.Rules[0]' 2>/dev/null || echo "   (SSE-S3 por defecto)"
  echo "== Lifecycle:"; s3api get-bucket-lifecycle-configuration --bucket "$BUCKET" --query 'Rules[].ID' 2>/dev/null || echo "   (sin reglas)"
  echo "== CORS:"; s3api get-bucket-cors --bucket "$BUCKET" --query 'CORSRules[].AllowedOrigins' 2>/dev/null || echo "   (sin CORS)"
  echo "== Bucket policy (Sids):"; politica_actual | "$PY" -c 'import json,sys
t=sys.stdin.read().strip(); p=json.loads(t) if t and t!="None" else {"Statement":[]}
print("   "+", ".join(s.get("Sid","(sin Sid)") for s in p.get("Statement",[])) if p.get("Statement") else "   (sin policy)")'
  [ -n "$KMS_ALIAS" ] && echo "== KMS $KMS_ALIAS: $(kms_arn || true)"
  [ -n "$SNS_TOPIC" ] && echo "== SNS $SNS_TOPIC: $(aws sns get-topic-attributes --region "$REGION" --topic-arn "$(sns_arn)" --query Attributes.TopicArn --output text 2>/dev/null || echo 'no existe')"
  return 0
}

plan() {
  verificar
  echo
  echo "== Plan (aplicar todo):"
  echo " - acceso-publico: BucketOwnerEnforced + Block Public Access $( [ "$(tiene_prefijo_publico)" = si ] && echo '(PARCIAL: hay un prefijo público; se conserva hasta migrar a CloudFront)' || echo '(COMPLETO)')"
  echo " - versionado: Enabled"
  echo " - ciclo-vida: abortar multipart a 7 días + expirar versiones no actuales a 30 días (se conservan otras reglas)"
  echo " - tls: Deny si aws:SecureTransport=false (Sid SoloTLS)"
  [ -n "$KMS_ALIAS" ] && echo " - kms: llave $KMS_ALIAS (crear si no existe, rotación anual) + cifrado por defecto con Bucket Key"
  [ -n "$SNS_TOPIC" ] && echo " - sns: tópico $SNS_TOPIC"
  [ -n "$CORS_ORIGENES" ] && echo " - cors: PUT desde $CORS_ORIGENES"
  echo " - iam: política de mínimo privilegio $( [ -n "$ROLE_NAME" ] && echo "en el rol $ROLE_NAME" || echo '(solo archivo; define ROLE_NAME para aplicarla)')"
  echo " - solo-kms: NO se incluye en 'todo'. Aplícalo aparte cuando el servicio ya use AWS_S3_KMS_KEY_ID."
}

# ----------------------------------------------------------------------------- pasos
paso_acceso_publico() {
  echo "== acceso-publico"
  s3api get-public-access-block --bucket "$BUCKET" --query PublicAccessBlockConfiguration 2>/dev/null | respaldo public-access-block || true
  s3api put-bucket-ownership-controls --bucket "$BUCKET" --ownership-controls 'Rules=[{ObjectOwnership=BucketOwnerEnforced}]'
  if [ "$(tiene_prefijo_publico)" = si ]; then
    echo "   La policy tiene lectura pública (imágenes de correo): se bloquean ACL pero se permite la policy."
    s3api put-public-access-block --bucket "$BUCKET" --public-access-block-configuration \
      "BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=false,RestrictPublicBuckets=false"
  else
    s3api put-public-access-block --bucket "$BUCKET" --public-access-block-configuration \
      "BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true"
  fi
}

paso_versionado() {
  echo "== versionado"
  s3api put-bucket-versioning --bucket "$BUCKET" --versioning-configuration Status=Enabled
}

paso_ciclo_vida() {
  echo "== ciclo-vida"
  local actual nueva
  actual="$(s3api get-bucket-lifecycle-configuration --bucket "$BUCKET" 2>/dev/null || echo '{}')"
  echo "$actual" | respaldo lifecycle
  nueva="$(ACTUAL="$actual" "$PY" - <<'PYEOF'
import json, os
cfg = json.loads(os.environ["ACTUAL"] or "{}")
propias = {"essenza-abortar-multipart", "essenza-versiones-no-actuales"}
reglas = [r for r in cfg.get("Rules", []) if r.get("ID") not in propias]
reglas += [
  {"ID": "essenza-abortar-multipart", "Status": "Enabled", "Filter": {},
   "AbortIncompleteMultipartUpload": {"DaysAfterInitiation": 7}},
  {"ID": "essenza-versiones-no-actuales", "Status": "Enabled", "Filter": {},
   "NoncurrentVersionExpiration": {"NoncurrentDays": 30}},
]
print(json.dumps({"Rules": reglas}))
PYEOF
)"
  s3api put-bucket-lifecycle-configuration --bucket "$BUCKET" --lifecycle-configuration "$nueva"
}

paso_tls() {
  echo "== tls"
  politica_actual | respaldo policy
  local nueva
  nueva="$(fusionar_policy "[{\"Sid\":\"SoloTLS\",\"Effect\":\"Deny\",\"Principal\":\"*\",\"Action\":\"s3:*\",\"Resource\":[\"arn:aws:s3:::$BUCKET\",\"arn:aws:s3:::$BUCKET/*\"],\"Condition\":{\"Bool\":{\"aws:SecureTransport\":\"false\"}}}]")"
  s3api put-bucket-policy --bucket "$BUCKET" --policy "$nueva"
}

paso_kms() {
  [ -n "$KMS_ALIAS" ] || { echo "== kms: omitido (KMS_ALIAS vacío)"; return; }
  echo "== kms"
  local arn; arn="$(kms_arn)"
  if [ -z "$arn" ] || [ "$arn" = "None" ]; then
    local id
    id="$(aws kms create-key --region "$REGION" --description "essenza documentos $ENTORNO" --query KeyMetadata.KeyId --output text)"
    aws kms create-alias --region "$REGION" --alias-name "$KMS_ALIAS" --target-key-id "$id"
    arn="$(kms_arn)"
    echo "   llave creada: $arn"
  fi
  aws kms enable-key-rotation --region "$REGION" --key-id "$arn"
  s3api get-bucket-encryption --bucket "$BUCKET" 2>/dev/null | respaldo encryption || true
  s3api put-bucket-encryption --bucket "$BUCKET" --server-side-encryption-configuration \
    "{\"Rules\":[{\"ApplyServerSideEncryptionByDefault\":{\"SSEAlgorithm\":\"aws:kms\",\"KMSMasterKeyID\":\"$arn\"},\"BucketKeyEnabled\":true}]}"
}

paso_sns() {
  [ -n "$SNS_TOPIC" ] || { echo "== sns: omitido (SNS_TOPIC vacío)"; return; }
  echo "== sns"
  aws sns create-topic --region "$REGION" --name "$SNS_TOPIC" --query TopicArn --output text
}

paso_cors() {
  [ -n "$CORS_ORIGENES" ] || { echo "== cors: omitido (CORS_ORIGENES vacío)"; return; }
  echo "== cors"
  local actual nueva
  actual="$(s3api get-bucket-cors --bucket "$BUCKET" 2>/dev/null || echo '{}')"
  echo "$actual" | respaldo cors
  nueva="$(ACTUAL="$actual" ORIGENES="$CORS_ORIGENES" "$PY" - <<'PYEOF'
import json, os
cfg = json.loads(os.environ["ACTUAL"] or "{}")
reglas = [r for r in cfg.get("CORSRules", []) if r.get("ID") != "essenza-carga-directa"]
reglas.append({
  "ID": "essenza-carga-directa",
  "AllowedOrigins": [o.strip() for o in os.environ["ORIGENES"].split(",") if o.strip()],
  "AllowedMethods": ["PUT"],
  "AllowedHeaders": ["content-type", "content-length", "cache-control", "x-amz-checksum-sha256",
                     "x-amz-sdk-checksum-algorithm", "x-amz-server-side-encryption",
                     "x-amz-server-side-encryption-aws-kms-key-id",
                     "x-amz-server-side-encryption-bucket-key-enabled"],
  "ExposeHeaders": ["ETag"],
  "MaxAgeSeconds": 3000,
})
print(json.dumps({"CORSRules": reglas}))
PYEOF
)"
  s3api put-bucket-cors --bucket "$BUCKET" --cors-configuration "$nueva"
}

politica_iam() {
  KMS="$(kms_arn)" SNS="$(sns_arn)" BUCKET="$BUCKET" "$PY" - <<'PYEOF'
import json, os
b = os.environ["BUCKET"]
st = [
  {"Sid": "ObjetosDelServicioDocumental", "Effect": "Allow",
   "Action": ["s3:PutObject", "s3:GetObject", "s3:DeleteObject", "s3:AbortMultipartUpload", "s3:GetObjectTagging"],
   "Resource": f"arn:aws:s3:::{b}/*"},
  # ListBucket: HeadObject de una clave inexistente responde 404 (y no 403) y la conciliación puede listar.
  {"Sid": "ListarBucketDocumental", "Effect": "Allow", "Action": ["s3:ListBucket"], "Resource": f"arn:aws:s3:::{b}"},
]
if os.environ.get("KMS") and os.environ["KMS"] != "None":
  st.append({"Sid": "LlaveKmsDocumentos", "Effect": "Allow", "Action": ["kms:GenerateDataKey", "kms:Decrypt"],
             "Resource": os.environ["KMS"]})
if os.environ.get("SNS"):
  st.append({"Sid": "EventosDocumentos", "Effect": "Allow", "Action": ["sns:Publish"], "Resource": os.environ["SNS"]})
print(json.dumps({"Version": "2012-10-17", "Statement": st}, indent=2))
PYEOF
}

paso_iam() {
  echo "== iam"
  mkdir -p "$RESPALDO_DIR"
  local archivo="$RESPALDO_DIR/iam-politica-servicio-$TS.json"
  politica_iam > "$archivo"
  echo "   política generada: $archivo"
  if [ -n "$ROLE_NAME" ]; then
    aws iam put-role-policy --role-name "$ROLE_NAME" --policy-name "essenza-documentos-s3-$ENTORNO" \
      --policy-document "file://$archivo"
    echo "   aplicada como política en línea del rol $ROLE_NAME"
  else
    echo "   (define ROLE_NAME para aplicarla al rol del servicio)"
  fi
}

paso_solo_kms() {
  [ -n "$KMS_ALIAS" ] || { echo "solo-kms requiere KMS_ALIAS" >&2; exit 1; }
  echo "== solo-kms (rechaza PutObject sin SSE-KMS; aplícalo SOLO con AWS_S3_KMS_KEY_ID ya configurado)"
  politica_actual | respaldo policy
  local nueva
  nueva="$(fusionar_policy "[{\"Sid\":\"SoloSubidasConSseKms\",\"Effect\":\"Deny\",\"Principal\":\"*\",\"Action\":\"s3:PutObject\",\"Resource\":\"arn:aws:s3:::$BUCKET/*\",\"Condition\":{\"StringNotEquals\":{\"s3:x-amz-server-side-encryption\":\"aws:kms\"}}}]")"
  s3api put-bucket-policy --bucket "$BUCKET" --policy "$nueva"
}

env_servicio() {
  echo "# Variables para amazon_services_essenza ($ENTORNO). Sin AWS_ACCESS_KEY_ID/SECRET: se usa el rol IAM."
  echo "AWS_REGION=$REGION"
  [ -n "$KMS_ALIAS" ] && echo "AWS_S3_KMS_KEY_ID=$KMS_ALIAS"
  [ -n "$SNS_TOPIC" ] && echo "AWS_S3_EVENTS_TOPIC_ARN=$(sns_arn)"
  echo "AWS_S3_AUTHZ_MODE=observe          # pasar a enforce tras revisar [authz-observacion] en el log"
  echo "AWS_SERVICES_ENFORCE_AUTH=false    # pasar a true tras revisar el log de observación"
  echo "AWS_S3_SCAN_MODE=off               # guardduty cuando Malware Protection esté activo en el bucket"
}

aplicar() {
  case "$PASO" in
    acceso-publico) paso_acceso_publico ;;
    versionado)     paso_versionado ;;
    ciclo-vida)     paso_ciclo_vida ;;
    tls)            paso_tls ;;
    kms)            paso_kms ;;
    sns)            paso_sns ;;
    cors)           paso_cors ;;
    iam)            paso_iam ;;
    solo-kms)       paso_solo_kms ;;
    todo)           paso_acceso_publico; paso_versionado; paso_ciclo_vida; paso_tls; paso_kms; paso_sns; paso_cors; paso_iam
                    echo; echo "Listo. Variables para el servicio:"; env_servicio ;;
    *) echo "Paso desconocido: '$PASO' (acceso-publico | versionado | ciclo-vida | tls | kms | sns | cors | iam | solo-kms | todo)" >&2; exit 1 ;;
  esac
}

case "$ACCION" in
  verificar) verificar ;;
  plan)      plan ;;
  aplicar)   aplicar ;;
  env)       env_servicio ;;
  iam-politica) politica_iam ;;
  *) echo "Acción desconocida: $ACCION (verificar | plan | aplicar <paso> | env | iam-politica)" >&2; exit 1 ;;
esac
