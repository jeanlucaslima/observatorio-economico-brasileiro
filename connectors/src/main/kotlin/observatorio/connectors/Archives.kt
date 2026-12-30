package observatorio.connectors

import observatorio.knowledge.Distribution
import observatorio.knowledge.Source

internal val STN = Source("stn", "STN", "Secretaria do Tesouro Nacional", "https://www.tesourotransparente.gov.br")

/**
 * Files kept as they are because their publisher overwrites or replaces them, and no parser reads them yet.
 *
 * Nothing here is an observation. `capture` keeps the bytes with their hash and how they were found, and `report`
 * lists them as waiting. Once a service reads a distribution, it moves to that publisher's own file.
 */
internal fun archives() = PortfolioPart(
    distributions = listOf(
        // The dataset and the service that reads the workbooks still linked are in `MapaDeEmpresas.kt`.
        Distribution("memp-mapa-de-empresas-files", MAPA.id, "Monthly workbooks linked from the open data page", MAPA.url),
        // The bulletins are the only record of the months before the monthly workbooks. They are PDFs, to be read by a person.
        Distribution(
            "memp-mapa-de-empresas-bulletins", MAPA.id, "Four-monthly bulletins, as PDF",
            "https://www.gov.br/empresas-e-negocios/pt-br/mapa-de-empresas/boletins-anteriores",
        ),
    ),
)
