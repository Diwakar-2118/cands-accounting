#!/usr/bin/env bash
# Runs the platform locally against REAL data (no demo profile, no synthetic data).
#
#  * The platform's own database (executions, exceptions, audit, saved configuration) is a local MongoDB on
#    127.0.0.1:27017 with its data in local-run/appdb. Set MONGOD_PATH to your mongod.exe if it is not found.
#  * The C&S source database is entered on the Configuration page (read-only user), or via MONGODB_* variables.
#  * First run creates local-run/.env with an admin login and an encryption key for saved secrets.
#    local-run/ is git-ignored – never commit it.
#
# Usage (Git Bash):  scripts/run-local.sh
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
RUN="$ROOT/local-run"
mkdir -p "$RUN/appdb"

# ---------------------------------------------------------------- first-run secrets
if [ ! -f "$RUN/.env" ]; then
  CR=$(ls ~/.m2/repository/org/springframework/security/spring-security-crypto/*/spring-security-crypto-*.jar | grep -v sources | tail -1)
  JCL=$(ls ~/.m2/repository/org/springframework/spring-jcl/*/spring-jcl-*.jar | grep -v sources | tail -1)
  PW=$(head -c 32 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 16)
  KEY=$(head -c 48 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 40)
  CP="$(cygpath -w "$CR" 2>/dev/null || echo "$CR");$(cygpath -w "$JCL" 2>/dev/null || echo "$JCL")"
  HASH=$(printf 'System.out.println(new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode("%s"));\n/exit\n' "$PW" \
         | jshell -q --class-path "$CP" 2>/dev/null | grep -o '\$2[aby]\$[0-9][0-9]\$[./A-Za-z0-9]\{53\}' | head -1)
  [ -n "$HASH" ] || { echo "Could not create the password hash (needs JDK 17 jshell and a Maven build)"; exit 1; }
  cat > "$RUN/.env" <<EOF
APP_MONGODB_URI='mongodb://127.0.0.1:27017/cs_validation_app'
PLATFORM_ADMIN_USER='${ADMIN_EMAIL:-admin@localhost}'
PLATFORM_ADMIN_PASSWORD_HASH='{bcrypt}$HASH'
PLATFORM_SECRET_KEY='$KEY'
PLATFORM_SCHEDULE_ZONE='Asia/Kolkata'
EOF
  echo "admin password: $PW" > "$RUN/admin-password.txt"
  echo "Created local-run/.env – admin password written to local-run/admin-password.txt"
fi
set -a; . "$RUN/.env"; set +a

# ---------------------------------------------------------------- application database (local mongod)
if ! (exec 3<>/dev/tcp/127.0.0.1/27017) 2>/dev/null; then
  MONGOD="${MONGOD_PATH:-$(ls ~/.embedmongo/fileSets/*/mongod.exe 2>/dev/null | head -1)}"
  [ -n "$MONGOD" ] && [ -x "$MONGOD" ] || { echo "mongod not found – install MongoDB or set MONGOD_PATH"; exit 1; }
  "$MONGOD" --dbpath "$(cygpath -w "$RUN/appdb" 2>/dev/null || echo "$RUN/appdb")" --bind_ip 127.0.0.1 --port 27017 \
            --logpath "$(cygpath -w "$RUN/mongod.log" 2>/dev/null || echo "$RUN/mongod.log")" &
  for _ in $(seq 1 30); do (exec 3<>/dev/tcp/127.0.0.1/27017) 2>/dev/null && break; sleep 1; done
fi

# ---------------------------------------------------------------- platform (live profile = real data)
JAR="$ROOT/backend/target/cs-accounting-validation-0.1.0-SNAPSHOT.jar"
[ -f "$JAR" ] || (cd "$ROOT/frontend" && npm ci && npm run build && cd "$ROOT/backend" && mvn -B -q package -DskipTests)
echo "Open http://localhost:${PORT:-8080}  (email: the PLATFORM_ADMIN_USER in local-run/.env, password in local-run/admin-password.txt)"
exec java -jar "$JAR" --spring.profiles.active=live
