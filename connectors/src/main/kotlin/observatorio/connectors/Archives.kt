package observatorio.connectors

import observatorio.knowledge.Dataset
import observatorio.knowledge.Distribution
import observatorio.knowledge.Source
import observatorio.source.Allowance

internal val STN = Source("stn", "STN", "Secretaria do Tesouro Nacional", "https://www.tesourotransparente.gov.br")

private val MTE = Source("mte", "MTE", "Ministério do Trabalho e Emprego", "https://www.gov.br/trabalho-e-emprego")
private val CONFAZ = Source("confaz", "CONFAZ", "Conselho Nacional de Política Fazendária", "https://www.confaz.fazenda.gov.br")

private const val MAPA_PANEL = "https://www.gov.br/empresas-e-negocios/pt-br/mapa-de-empresas/painel-mapa-de-empresas"

/** The licence is the one the footer of the site states. It allows no derived works, so republishing needs a decision. */
private val CAGED = Dataset(
    "mte-novo-caged", "NOVO_CAGED", "Novo CAGED: tabelas do emprego formal", MTE.id,
    "https://www.gov.br/trabalho-e-emprego/pt-br/acesso-a-informacao/acoes-e-programas/programas-projetos-acoes-obras-e-atividades/estatisticas-trabalho/novo-caged/meses-anteriores",
    "CC BY-ND 3.0",
)

/** The licence is the one its dados.gov.br entry states. That entry links the workbook by CNAE only. */
private val STATE_TAXES = Dataset(
    "confaz-state-taxes", "BOLETIM_TRIBUTOS_ESTADUAIS", "Boletim de Arrecadação dos Tributos Estaduais", CONFAZ.id,
    "https://dados.gov.br/dados/conjuntos-dados/boletim-de-arrecadacao-dos-tributos-estaduais", "CC BY",
)

/** The licence is the one the Banco Central's open data catalogue states for IFData. */
private val IFDATA = Dataset(
    "bcb-ifdata", "IFDATA", "IF.data: dados selecionados de instituições financeiras", BCB.id, "https://www3.bcb.gov.br/ifdata/", "ODbL",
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
    sources = listOf(MTE, CONFAZ),
    datasets = listOf(CAGED, STATE_TAXES, IFDATA, SCR_DATA),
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
        // Two classifications that are not one series: the agreement that defines them changed in January 2024.
        Distribution(
            "confaz-state-taxes-by-sector", STATE_TAXES.id, "Workbook by economic sector, 1997 to 2023",
            "https://www.confaz.fazenda.gov.br/boletim-arrecadacao/setor-economico",
        ),
        Distribution(
            "confaz-state-taxes-by-cnae", STATE_TAXES.id, "Workbook by CNAE division, from 2024", "https://www.confaz.fazenda.gov.br/boletim-arrecadacao/cnae",
        ),
        Distribution("bcb-ifdata-files", IFDATA.id, "The JSON files that the query page reads", "https://www3.bcb.gov.br/ifdata/rest/relatorios2025a2030"),
        // The page builds the CSV in the browser and adds up the totals by segment itself: the Banco Central does not state them.
        Distribution("bcb-ifdata-page-exports", IFDATA.id, "CSV files made by the query page, for checking a reader. Not data", IFDATA.url),
        // One address for each year since 2012, `scrdata_2025.zip` for example, and each may be replaced at any time. It states no totals.
        Distribution("bcb-scr-data-files", SCR_DATA.id, "Yearly ZIP files, version 2 of the method", "https://www.bcb.gov.br/pda/desig/"),
    ),
    allowances = mapOf(
        "mte-novo-caged-tables" to Allowance(perFile = 512L shl 20, inAll = 1L shl 30),
        "bcb-scr-data-files" to Allowance(perFile = 512L shl 20, inAll = 3L shl 30),
    ),
)
