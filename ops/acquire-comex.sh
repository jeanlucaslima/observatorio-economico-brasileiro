#!/bin/bash
# Downloads the MDIC's workbooks of monthly trade (totals, states, categories and partners) into the inbox and
# records how they were acquired.
#   ops/acquire-comex.sh [--actor WHO]
# Run it by hand, then `ops/observatorio.sh ingest`. It is not part of the nightly run.
# The series by partner are ingested only when named: the last line printed is the command that does it.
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

# acquire ADDRESS FILE DISTRIBUTION
acquire() {
    local url=$1 file=$2
    # A file is replaced only by a whole new one.
    curl --fail --silent --show-error --location --max-time 300 --max-filesize 33554432 -A "Mozilla/5.0" -o "$inbox/.$file.part" "$url" \
        || die "Could not download $url. Nothing was changed for it"
    # The server answers some addresses with a page or a script and status 200. A workbook is a zip.
    [ "$(head -c 2 "$inbox/.$file.part")" = PK ] || die "$url did not answer with a workbook. Nothing was changed for it"
    mv "$inbox/.$file.part" "$inbox/$file"
    "$(dirname "$0")/observatorio.sh" capture "$3" --actor "$actor" --page "$page" --origin "$url" \
        --note "Downloaded with curl, which verified the server's certificate" "mdic-comex/$file"
    sleep 2
}

for pair in total:TOTAL.xlsx state:ESTADO.xlsx cgce:CGCE.xlsx; do
    file=${pair#*:}
    acquire "$base/$file" "$file" "mdic-comex-${pair%%:*}"
done

# One workbook for each flow and partner: our name for the partner, then theirs as the address has it.
series=https://balanca.mdic.gov.br/balanca/publicacoes_dados_consolidados/tabelas/pg_series_historicas
page=https://balanca.mdic.gov.br/balanca/publicacoes_dados_consolidados/pg.html
partner_series=()
for partner in \
    chn:CHINA \
    usa:ESTADOS%20UNIDOS \
    arg:ARGENTINA \
    can:CANAD%C3%81 \
    jpn:JAP%C3%83O \
    deu:ALEMANHA \
    esp:ESPANHA \
    chl:CHILE \
    mex:M%C3%89XICO \
    "nld:PA%C3%8DSES%20BAIXOS%20(HOLANDA)" \
    european-union:UNI%C3%83O%20EUROPEIA%20-%20UE \
    north-america:AM%C3%89RICA%20DO%20NORTE \
    south-america:AM%C3%89RICA%20DO%20SUL \
    "asia-excl-middle-east:%C3%81SIA%20(EXCLUSIVE%20ORIENTE%20M%C3%89DIO)" \
    middle-east:ORIENTE%20M%C3%89DIO \
    africa:%C3%81FRICA; do
    slug=${partner%%:*}
    for flow in EXP:exports IMP:imports; do
        acquire "$series/${flow%:*}_MENSAL_${partner#*:}.xlsx" "partner-${flow#*:}-$slug.xlsx" "mdic-comex-partner-${flow#*:}-$slug"
        partner_series+=("mdic-comex-${flow#*:}-fob-usd-million-partner-$slug")
    done
done

echo "For the series by partner: ops/observatorio.sh ingest ${partner_series[*]}"
