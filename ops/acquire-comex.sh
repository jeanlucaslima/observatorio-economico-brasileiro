#!/bin/bash
# Downloads the MDIC's three workbooks of monthly trade into the inbox and records how they were acquired.
#   ops/acquire-comex.sh [--actor WHO]
# Run it by hand, then `ops/observatorio.sh ingest`. It is not part of the nightly run.
#
# Why: balanca.mdic.gov.br sends its certificate without the intermediate one that signs it. The JDK refuses that
# chain, and this project never turns verification off. curl verifies the same certificate, completing the chain
# the way the certificate itself says to. If curl cannot verify it either, nothing is kept.
. "$(dirname "$0")/lib.sh"

actor="person:$(id -un) (ops/acquire-comex.sh)"
if [ "${1:-}" = --actor ]; then actor=${2:?--actor needs a value}; fi
base=https://balanca.mdic.gov.br/balanca/SH
page=https://www.gov.br/mdic/pt-br/assuntos/comercio-exterior/estatisticas/base-de-dados-bruta
inbox="$OBSERVATORIO_HOME/inbox/mdic-comex"
mkdir -p "$inbox"

for pair in total:TOTAL.xlsx state:ESTADO.xlsx cgce:CGCE.xlsx; do
    file=${pair#*:}
    # A file is replaced only by a whole new one.
    curl --fail --silent --show-error --location --max-time 300 --max-filesize 33554432 -A "Mozilla/5.0" -o "$inbox/.$file.part" "$base/$file" \
        || die "Could not download $base/$file. Nothing was changed for it"
    mv "$inbox/.$file.part" "$inbox/$file"
    "$(dirname "$0")/observatorio.sh" capture "mdic-comex-${pair%%:*}" --actor "$actor" --page "$page" --origin "$base/$file" \
        --note "Downloaded with curl, which verified the server's certificate" "mdic-comex/$file"
    sleep 2
done
