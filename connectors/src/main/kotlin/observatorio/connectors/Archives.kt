package observatorio.connectors

import observatorio.knowledge.Dataset
import observatorio.knowledge.Distribution
import observatorio.knowledge.Source

internal val STN = Source("stn", "STN", "Secretaria do Tesouro Nacional", "https://www.tesourotransparente.gov.br")

/**
 * Files kept as they are because their publisher overwrites or replaces them, and no parser reads them yet.
 *
 * Nothing here is an observation. `capture` keeps the bytes with their hash and how they were found, and `report`
 * lists them as waiting. Once a service reads a distribution, it moves to that publisher's own file.
 */
internal fun archives(): PortfolioPart {
    val memp = Source("memp", "MEMP", "Ministério do Empreendedorismo, da Microempresa e da Empresa de Pequeno Porte", "https://www.gov.br/memp")
    val epe = Source("epe", "EPE", "Empresa de Pesquisa Energética", "https://www.epe.gov.br")
    val worldBank = Source("world-bank", "WB", "World Bank", "https://www.worldbank.org")

    val mapa = Dataset(
        "memp-mapa-de-empresas", "MAPA_EMPRESAS", "Mapa de Empresas: arquivos mensais de dados", memp.id,
        "https://www.gov.br/memp/pt-br/acesso-a-informacao/dados-abertos/repositorio-de-dados-abertos",
    )
    val dpf = Dataset(
        "stn-dpf-stock", "DPF_ESTOQUE", "Estoque da Dívida Pública Federal", STN.id,
        "https://www.tesourotransparente.gov.br/ckan/dataset/estoque-da-divida-publica-federal", "ODbL",
    )
    val consumption = Dataset(
        "epe-electricity-consumption", "EPE_CONSUMO", "Consumo mensal de energia elétrica por classe", epe.id,
        "https://www.epe.gov.br/pt/publicacoes-dados-abertos/publicacoes/consumo-de-energia-eletrica",
    )
    val pinkSheet = Dataset(
        "world-bank-pink-sheet", "PINK_SHEET", "Commodity Price Data (The Pink Sheet)", worldBank.id,
        "https://www.worldbank.org/en/research/commodity-markets", "CC BY 4.0",
    )
    return PortfolioPart(
        sources = listOf(memp, epe, worldBank, STN),
        datasets = listOf(mapa, dpf, consumption, pinkSheet),
        distributions = listOf(
            Distribution("memp-mapa-de-empresas-files", mapa.id, "Monthly workbooks linked from the open data page", mapa.url),
            Distribution("stn-dpf-stock-ckan", dpf.id, "Files of the Tesouro Transparente catalogue, overwritten each month", dpf.url),
            Distribution("epe-electricity-consumption-files", consumption.id, "Workbooks overwritten each month", consumption.url),
            Distribution("world-bank-pink-sheet-files", pinkSheet.id, "Monthly and annual historical workbooks, replaced each month", pinkSheet.url),
        ),
    )
}
