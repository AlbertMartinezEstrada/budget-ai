#!/usr/bin/env bash
# Còpia xifrada de la base de dades fora del servidor (Linux). Guia: DESPLIEGUE.md.
#
#   scripts/backup-remote.sh --prepara    crea el magatzem de còpies, només el primer cop
#   scripts/backup-remote.sh              fa una còpia, la puja i esborra les velles
#   scripts/backup-remote.sh --comprova   baixa l'última i la restaura en una base de dades a part
#   scripts/backup-remote.sh --baixa copia.sql   desxifra l'última, per a restore.sh
#
# Fa servir restic, que xifra abans de pujar: qui guarda les còpies no les pot
# llegir. Es conserven les de 30 dies i, a més, una de cada mes durant 12 mesos.
#
# La configuració és a .env.backup, a l'arrel del projecte (mai al repositori):
# RESTIC_REPOSITORY, RESTIC_PASSWORD i les claus del magatzem. Sense la
# RESTIC_PASSWORD les còpies no es poden obrir: cal tenir-la també en un altre
# lloc que no sigui el servidor.

set -euo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
config_file="$script_dir/../.env.backup"
mkdir -p "$script_dir/../logs"
log_file="$script_dir/../logs/backup.log"
file_in_repository="budget.sql"
tag="budget-ai"
check_container="budget_comprova_copia"

log() {
    echo "$1"
    echo "[$(date '+%Y-%m-%d %H:%M:%S')] (remota) $1" >> "$log_file"
}

fail() {
    log "ERROR: $1" >&2
    exit 1
}

usage() {
    sed -n '2,7p' "$0" | sed 's/^# \{0,1\}//'
}

command -v restic > /dev/null || fail "falta restic (sudo apt install restic)."
[ -f "$config_file" ] || fail "falta $config_file. Què hi va: DESPLIEGUE.md."

set -a
# shellcheck disable=SC1090
. "$config_file"
set +a
[ -n "${RESTIC_REPOSITORY:-}" ] || fail "falta RESTIC_REPOSITORY a .env.backup."
[ -n "${RESTIC_PASSWORD:-}" ] || fail "falta RESTIC_PASSWORD a .env.backup."

# La còpia sense xifrar només existeix aquí, i s'esborra passi el que passi.
umask 077
work_dir="$(mktemp -d)"
cleanup() {
    rm -rf "$work_dir"
    docker rm -f "$check_container" > /dev/null 2>&1 || true
}
trap cleanup EXIT

prepare_repository() {
    restic init || fail "no s'ha pogut crear el magatzem $RESTIC_REPOSITORY."
    log "Magatzem creat: $RESTIC_REPOSITORY"
}

make_copy() {
    # backup.sh comprova que el bolcat sigui sencer.
    "$script_dir/backup.sh" "$work_dir" || fail "la còpia de la base de dades ha fallat."
    local dump_file
    dump_file="$(find "$work_dir" -name 'budget_*.sql' | head -n 1)"

    # Sempre amb el mateix nom: restic només puja el que ha canviat.
    mv "$dump_file" "$work_dir/$file_in_repository"
    (cd "$work_dir" && restic backup --quiet --tag "$tag" "$file_in_repository") \
        || fail "no s'ha pogut pujar la còpia a $RESTIC_REPOSITORY."

    # Per etiqueta i no per carpeta, que és una de temporal diferent cada dia:
    # comptant-les per separat no se n'esborraria mai cap.
    restic forget --quiet --tag "$tag" --group-by tags --keep-daily 30 --keep-monthly 12 --prune \
        || fail "la còpia s'ha pujat, però no s'han pogut esborrar les velles."
    log "Còpia xifrada pujada a $RESTIC_REPOSITORY"

    # Des de cron un error no es veu. Amb un servei com healthchecks.io, el que
    # avisa és que un dia no arribi aquesta crida.
    if [ -n "${BACKUP_PING_URL:-}" ]; then
        curl -fsS -m 10 --retry 3 -o /dev/null "$BACKUP_PING_URL" || log "AVÍS: no s'ha pogut avisar a BACKUP_PING_URL."
    fi
}

# Files de les taules que no poden faltar, a la base de dades d'un contenidor.
count_rows() {
    docker exec "$1" sh -c 'psql -X -tA -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "
        SELECT (SELECT count(*) FROM transactions) || '"' moviments, '"' ||
               (SELECT count(*) FROM accounts) || '"' comptes, '"' ||
               (SELECT count(*) FROM categories) || '"' categories'"'"'
}

# Desxifra l'última còpia i comprova que sigui sencera.
download_copy() {
    local destination="$1"
    local snapshot_path
    snapshot_path="$(restic ls latest --tag "$tag" | grep "/$file_in_repository\$" | head -n 1)"
    [ -n "$snapshot_path" ] || fail "no hi ha cap còpia a $RESTIC_REPOSITORY."
    restic dump --tag "$tag" latest "$snapshot_path" > "$destination" || fail "no s'ha pogut baixar l'última còpia."
    grep -q "PostgreSQL database dump complete" "$destination" || fail "l'última còpia està tallada."
}

check_copy() {
    restic check --quiet || fail "el magatzem de còpies té errors."
    download_copy "$work_dir/$file_in_repository"

    # La mateixa imatge que la base de dades de debò: una altra podria no tenir
    # les extensions que la còpia necessita.
    local image
    image="$(docker inspect -f '{{.Config.Image}}' budget_db 2> /dev/null || echo pgvector/pgvector:pg17)"
    docker run -d --name "$check_container" --network none \
        -e POSTGRES_USER=comprova -e POSTGRES_DB=comprova -e POSTGRES_HOST_AUTH_METHOD=trust "$image" > /dev/null
    local attempt
    for attempt in $(seq 1 60); do
        docker exec "$check_container" pg_isready -q -h 127.0.0.1 -U comprova && break
        [ "$attempt" -lt 60 ] || fail "la base de dades de prova no arrenca."
        sleep 1
    done
    docker exec -i "$check_container" psql -X -q -o /dev/null -v ON_ERROR_STOP=1 --single-transaction \
        -U comprova -d comprova < "$work_dir/$file_in_repository" || fail "l'última còpia no es pot restaurar."

    log "L'última còpia es restaura bé: $(count_rows "$check_container")"
    if [ "$(docker inspect -f '{{.State.Running}}' budget_db 2> /dev/null)" = "true" ]; then
        log "Ara mateix a l'aplicació hi ha: $(count_rows budget_db)"
    fi
}

case "${1:-}" in
    "") make_copy ;;
    --prepara) prepare_repository ;;
    --comprova) check_copy ;;
    --baixa)
        [ -n "${2:-}" ] || { usage >&2; exit 1; }
        [ ! -e "$2" ] || fail "$2 ja existeix."
        download_copy "$2"
        log "Última còpia baixada a $2. Per restaurar-la: scripts/restore.sh $2"
        ;;
    -h|--help) usage ;;
    *) usage >&2; exit 1 ;;
esac
