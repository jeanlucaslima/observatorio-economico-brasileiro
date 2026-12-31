package observatorio.connectors

import observatorio.knowledge.Dataset
import observatorio.knowledge.Distribution
import observatorio.knowledge.Source
import observatorio.source.Allowance

internal val STN = Source("stn", "STN", "Secretaria do Tesouro Nacional", "https://www.tesourotransparente.gov.br")

internal val MTE = Source("mte", "MTE", "Ministério do Trabalho e Emprego", "https://www.gov.br/trabalho-e-emprego")

private const val MAPA_PANEL = "https://www.gov.br/empresas-e-negocios/pt-br/mapa-de-empresas/painel-mapa-de-empresas"

/** The licence is the one the footer of the site states. It allows no derived works, so republishing needs a decision. */
private val CAGED = Dataset(
    "mte-novo-caged", "NOVO_CAGED", "Novo CAGED: tabelas do emprego formal", MTE.id,
    "https://www.gov.br/trabalho-e-emprego/pt-br/acesso-a-informacao/acoes-e-programas/programas-projetos-acoes-obras-e-atividades/estatisticas-trabalho/novo-caged/meses-anteriores",
    "CC BY-ND 3.0",
)

/** The licence is the one the Banco Central's open data catalogue states for SCR.data. */
private val SCR_DATA = Dataset(
    "bcb-scr-data", "SCR_DATA", "SCR.data: operações de crédito do Sistema Financeiro Nacional", BCB.id, "https://dadosabertos.bcb.gov.br/dataset/scr_data", "ODbL",
)

/**
 * Files kept as they are because their publisher overwrites or replaces them, and no parser reads them yet.
 *
 * Nothing here is an observation. `capture` keeps the bytes with their hash and how they were found, and `report`
 * lists them as waiting. Once a service reads a distribution, it moves to that publisher's own file.
 */
internal fun archives() = PortfolioPart(
    sources = listOf(MTE),
    datasets = listOf(CAGED, SCR_DATA),
    distributions = listOf(
        // The dataset and the service that reads the workbooks still linked are in `MapaDeEmpresas.kt`.
        Distribution("memp-mapa-de-empresas-files", MAPA.id, "Monthly workbooks linked from the open data page", MAPA.url),
        // The bulletins are the only record of the months before the monthly workbooks. They are PDFs, to be read by a person.
        Distribution(
            "memp-mapa-de-empresas-bulletins", MAPA.id, "Four-monthly bulletins, as PDF",
            "https://www.gov.br/empresas-e-negocios/pt-br/mapa-de-empresas/boletins-anteriores",
        ),
        // Openings and closures by date, as today's register has them. What a figure was when it was published is in the bulletins.
        Distribution("memp-mapa-de-empresas-panel", MAPA.id, "Tables exported from the panels, one selection at a time", MAPA_PANEL),
        Distribution("memp-mapa-de-empresas-documentation", MAPA.id, "Manuals of the panels. Not data", MAPA_PANEL),
        // Each edition restates every month since January 2020.
        Distribution("mte-novo-caged-tables", CAGED.id, "The workbook of tables of each monthly edition", CAGED.url),
        // One address for each year since 2012, `scrdata_2025.zip` for example, and each may be replaced at any time. It states no totals.
        Distribution("bcb-scr-data-files", SCR_DATA.id, "Yearly ZIP files, version 2 of the method", "https://www.bcb.gov.br/pda/desig/"),
    ),
    allowances = mapOf(
        "mte-novo-caged-tables" to Allowance(perFile = 512L shl 20, inAll = 1L shl 30),
        "bcb-scr-data-files" to Allowance(perFile = 512L shl 20, inAll = 3L shl 30),
    ),
)
