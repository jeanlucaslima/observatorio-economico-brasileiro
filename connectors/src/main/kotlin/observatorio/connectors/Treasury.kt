package observatorio.connectors

import observatorio.knowledge.Dataset
import observatorio.knowledge.Distribution

internal val RTN = Dataset(
    "stn-rtn", "RTN", "Resultado do Tesouro Nacional: série histórica", STN.id,
    "https://www.tesourotransparente.gov.br/publicacoes/boletim-resultado-do-tesouro-nacional-rtn", "ODbL",
)

/** The workbook attached to each month's bulletin. Every edition restates recent months, and each has an address of its own. */
internal val RTN_PUBLICATION = Distribution("stn-rtn-publication", RTN.id, "Historical series workbook attached to the monthly bulletin", RTN.url)

/** The copy in the Tesouro Transparente catalogue: one address, overwritten, and seen to lag the bulletin by days. */
internal val RTN_CKAN = Distribution(
    "stn-rtn-ckan", RTN.id, "Historical series workbook in the Tesouro Transparente catalogue",
    "https://www.tesourotransparente.gov.br/ckan/dataset/resultado-do-tesouro-nacional",
)

/** The National Treasury's statistics of the central government. */
internal fun treasury() = PortfolioPart(sources = listOf(STN), datasets = listOf(RTN), distributions = listOf(RTN_PUBLICATION, RTN_CKAN))
