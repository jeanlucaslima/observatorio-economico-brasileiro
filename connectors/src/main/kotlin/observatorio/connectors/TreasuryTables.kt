package observatorio.connectors

import java.time.YearMonth

/** What the columns of a table are, and in what its values are stated. */
internal enum class RtnKind(val unit: String) {
    MONTHLY_AMOUNT("R\$ Milhões - Valores Correntes"),

    /** Calendar years. The sheet says "% do PIB", but its cells hold fractions, such as 0.226, that are only shown as percentages. */
    YEARLY_SHARE_OF_GDP("% do PIB"),
}

/** Within a table, the row labelled [whole] is the sum of the lines [parts], less the lines [less]. */
internal class RtnSum(val whole: String, val parts: List<String>, val less: List<String> = emptyList())

/**
 * A sheet of the workbook that we read. [title] holds the words its title must have, and [description] says what its lines are.
 *
 * [others] matches the numbered lines we know of and leave unread. Any other is reported, as news about the table.
 */
internal class RtnTable(
    val sheet: String, val title: List<String>, val lines: List<RtnLine>, val description: String,
    val kind: RtnKind = RtnKind.MONTHLY_AMOUNT, val others: Regex, val sums: List<RtnSum> = emptyList(),
) {
    /** Table 1.1 is read line by line. Of any other, a line that is not where it should be puts the whole sheet in doubt. */
    val main get() = sheet == MAIN

    companion object {
        const val MAIN = "1.1"
    }
}

internal val RTN_PRIMARY_RESULT = RtnTable(
    RtnTable.MAIN, listOf("Resultado Primário do Governo Central", "Mensal"), RTN_LINES, "Central government, cash basis, above the line (RTN table 1.1)",
    others = Regex("""^(8|9|10)\. """),
)

/** Lines of [sheet]. [since] is the first period the table states them for: see [RtnLine.since]. */
private class Lines(private val sheet: String, private val since: String) {
    fun of(code: String, label: String, title: String, since: String = this.since) = RtnLine(code, label, title, sheet, YearMonth.parse(since))

    /** A line whose label is its code and [name]. */
    fun named(code: String, name: String, title: String, since: String = this.since) = of(code, "$code $name", title, since)
}

/** The functions of government, as the federal budget classifies its spending, in the order of table 1.3. */
private val FUNCTIONS = listOf(
    "Legislativa" to "legislative", "Judiciária" to "judiciary", "Essencial à Justiça" to "essential to justice", "Administração" to "administration",
    "Defesa Nacional" to "national defence", "Segurança Pública" to "public security", "Relações Exteriores" to "foreign relations",
    "Assistência Social" to "social assistance", "Previdência Social" to "social security", "Saúde" to "health", "Trabalho" to "labour",
    "Educação" to "education", "Cultura" to "culture", "Direitos da Cidadania" to "citizenship rights", "Urbanismo" to "urban development",
    "Habitação" to "housing", "Saneamento" to "sanitation", "Gestão Ambiental" to "environmental management", "Ciência e Tecnologia" to "science and technology",
    "Agricultura" to "agriculture", "Organização Agrária" to "agrarian organisation", "Indústria" to "industry", "Comércio e Serviços" to "commerce and services",
    "Comunicações" to "communications", "Energia" to "energy", "Transporte" to "transport", "Desporto e Lazer" to "sport and leisure", "Encargos Especiais" to "special charges",
)

/** Table 1.2 repeats 1.1 and breaks some of its lines down. Only the breakdowns are read. */
private val DETAIL = RtnTable(
    "1.2", listOf("Resultado Primário do Governo Central", "Mensal"),
    with(Lines("1.2", "1997-01")) {
        listOf(
            of("1.1.02.1", "1.1.02.1 IPI - Fumo", "IPI on tobacco"),
            of("1.1.02.2", "1.1.02.2 IPI - Bebidas", "IPI on beverages", "2000-01"),
            of("1.1.02.3", "1.1.02.3 IPI - Automóveis", "IPI on motor vehicles", "2000-01"),
            of("1.1.02.4", "1.1.02.4 IPI - Vinculado à importação", "IPI on imports", "2000-01"),
            // Before 2000 this line also held the three above.
            of("1.1.02.5", "1.1.02.5 IPI - Outros", "IPI on other products", "2000-01"),
            of("1.1.03.1", "1.1.03.1 I.R. - Pessoa Física", "Income tax of individuals"),
            of("1.1.03.2", "1.1.03.2 I.R. - Pessoa Jurídica", "Income tax of companies"),
            of("1.1.03.3", "1.1.03.3 I.R. - Retido na fonte", "Income tax withheld at source"),
            of("1.1.03.3.1", "1.1.03.3.1 IRRF - Rendimentos do Trabalho", "Income tax withheld on labour income"),
            of("1.1.03.3.2", "1.1.03.3.2 IRRF - Rendimentos do Capital", "Income tax withheld on capital income"),
            of("1.1.03.3.3", "1.1.03.3.3 IRRF - Rendimentos de Residentes no Exterior", "Income tax withheld on income of residents abroad"),
            of("1.1.03.3.4", "1.1.03.3.4 IRRF - Outros Rendimentos", "Income tax withheld on other income"),
            of("1.3.1", "1.3.1 Arrecadação Líquida para o RGPS - Urbana", "Net social security (RGPS) collection, urban", "2001-01"),
            of("1.3.2", "1.3.2 Arrecadação Líquida para o RGPS - Rural", "Net social security (RGPS) collection, rural", "2001-01"),
            of("1.4.2.1", "1.4.2.1 Banco do Brasil", "Dividends from Banco do Brasil", "2000-01"),
            of("1.4.2.2", "1.4.2.2 BNB", "Dividends from Banco do Nordeste (BNB)", "2000-01"),
            of("1.4.2.3", "1.4.2.3 BNDES", "Dividends from BNDES", "2000-01"),
            of("1.4.2.4", "1.4.2.4 Caixa Econômica Federal", "Dividends from Caixa Econômica Federal", "2000-01"),
            of("1.4.2.5", "1.4.2.5 Empresa Brasileira de Correios e Telégrafos (Correios)", "Dividends from Correios", "2000-01"),
            of("1.4.2.6", "1.4.2.6 Eletrobrás", "Dividends from Eletrobras", "2000-01"),
            of("1.4.2.7", "1.4.2.7 IRB", "Dividends from IRB", "2000-01"),
            of("1.4.2.8", "1.4.2.8 Petrobras", "Dividends from Petrobras", "2000-01"),
            of("1.4.2.9", "1.4.2.9 Demais Dividendos e Participações", "Other dividends and equity income", "2000-01"),
            of("4.1.1", "4.1.1 Benefícios Previdenciários - Urbano", "Social security benefits (RGPS), urban", "2001-01"),
            of("4.1.1.1", "4.1.1.1 Sent. Judiciais e Precatórios de Benefícios Previdenciários - Urbano", "Court-ordered social security benefits, urban", "2009-01"),
            of("4.1.2", "4.1.2 Benefícios Previdenciários - Rural", "Social security benefits (RGPS), rural", "2001-01"),
            of("4.1.2.1", "4.1.2.1 Sent. Judiciais e Precatórios de Benefícios Previdenciários - Rural", "Court-ordered social security benefits, rural", "2009-01"),
            of("4.2.1", "4.2.1 Sent. Judiciais e Precatórios de Pessoal e Encargos", "Court-ordered personnel expenditure", "2006-01"),
            of("4.3.01.1", "4.3.01.1 Abono", "Salary bonus (abono)", "2009-01"),
            of("4.3.01.2", "4.3.01.2 Seguro Desemprego", "Unemployment insurance", "2009-01"),
            of("4.3.01.2.1", "4.3.01.2.1 d/q Seguro Defeso", "Unemployment insurance of fishermen in closed season (seguro defeso)", "2009-01"),
            of("4.3.05.1", "4.3.05.1 Sentenças Judiciais e Precatórios de BPC/LOAS", "Court-ordered continuous cash benefits (BPC/LOAS)", "2010-01"),
            of("4.3.15.1", "4.3.15.1 Operações Oficiais de Crédito e Reordenamento de Passivos", "Official credit operations and restructuring of liabilities"),
            of("4.3.15.1.1", "4.3.15.1.1 Equalização de custeio agropecuário", "Interest equalisation of farm working capital"),
            of("4.3.15.1.2", "4.3.15.1.2 Equalização de invest. rural e agroindustrial", "Interest equalisation of rural and agro-industrial investment", "1999-01"),
            of("4.3.15.1.3", "4.3.15.1.3 Política de preços agrícolas", "Farm price policy"),
            of("4.3.15.1.4", "4.3.15.1.4 Pronaf", "Family farming programme (Pronaf)"),
            of("4.3.15.1.5", "4.3.15.1.5 Proex", "Export financing programme (Proex)"),
            of("4.3.15.1.14", "4.3.15.1.14 Programa de Sustentação ao Investimento - PSI", "Investment support programme (PSI)", "2011-06"),
            of("4.3.15.2", "4.3.15.2 Proagro", "Farm insurance (Proagro)", "2003-02"),
            of("4.4.1.1", "4.4.1.1 Benefícios a servidores públicos", "Benefits to civil servants", "2008-01"),
            of("4.4.1.2", "4.4.1.2 Bolsa Família e Auxílio Brasil", "Bolsa Família and Auxílio Brasil", "2008-01"),
            of("4.4.1.3", "4.4.1.3 Saúde", "Mandatory expenditure with flow control: health", "2008-01"),
            of("4.4.1.4", "4.4.1.4 Educação", "Mandatory expenditure with flow control: education", "2008-01"),
            of("4.4.1.5", "4.4.1.5 Demais", "Mandatory expenditure with flow control: other", "2008-01"),
            of("4.4.2.1", "4.4.2.1 Saúde", "Discretionary expenditure: health", "2008-01"),
            of("4.4.2.2", "4.4.2.2 Educação", "Discretionary expenditure: education", "2008-01"),
            of("4.4.2.3", "4.4.2.3 Defesa", "Discretionary expenditure: defence", "2008-01"),
            of("4.4.2.4", "4.4.2.4 Transporte", "Discretionary expenditure: transport", "2008-01"),
            of("4.4.2.5", "4.4.2.5 Administração", "Discretionary expenditure: administration", "2008-01"),
            of("4.4.2.6", "4.4.2.6 Ciência e Tecnologia", "Discretionary expenditure: science and technology", "2008-01"),
            of("4.4.2.7", "4.4.2.7 Segurança Pública", "Discretionary expenditure: public security", "2008-01"),
            of("4.4.2.8", "4.4.2.8 Assistência Social", "Discretionary expenditure: social assistance", "2008-01"),
            of("4.4.2.9", "4.4.2.9 Demais", "Discretionary expenditure: other", "2008-01"),
        )
    },
    "Central government, cash basis, above the line (RTN table 1.2)",
    others = Regex("""^(1\.4\.8\.1|4\.3\.15\.1\.\d+(\.\d+)?|4\.3\.15\.[34]|4\.3\.20\.\d|6\.4|8\.|9\.|10\.) """),
    sums = listOf(
        RtnSum("1.1.02 IPI", (1..5).map { "1.1.02.$it" }),
        RtnSum("1.1.03 Imposto sobre a Renda", (1..3).map { "1.1.03.$it" }),
        RtnSum("1.1.03.3 I.R. - Retido na fonte", (1..4).map { "1.1.03.3.$it" }),
        RtnSum("1.3 - Arrecadação Líquida para o RGPS", listOf("1.3.1", "1.3.2")),
        RtnSum("1.4.2 Dividendos e Participações", (1..9).map { "1.4.2.$it" }),
        RtnSum("4.1 Benefícios Previdenciários", listOf("4.1.1", "4.1.2")),
        RtnSum("4.3.01 Abono e Seguro Desemprego", listOf("4.3.01.1", "4.3.01.2")),
        RtnSum("4.4.1 Obrigatórias com Controle de Fluxo", (1..5).map { "4.4.1.$it" }),
        RtnSum("4.4.2 Despesas Discricionárias", (1..9).map { "4.4.2.$it" }),
    ),
)

private val INVESTMENT = RtnTable(
    "1.3", listOf("Investimento do Governo Central", "Mensal"),
    with(Lines("1.3", "2008-01")) {
        listOf(
            of("1", "1. INVESTIMENTO TOTAL (1 + 2 + 3)", "Total investment"),
            named("1.1", "Investimentos (GND 4)", "Investment proper (expenditure group 4)"),
        ) + FUNCTIONS.mapIndexed { i, (name, title) -> named("1.1.%02d".format(i + 1), name, "Investment proper: $title") } + listOf(
            of("1.2", "1.2. Inversões Financeiras (GND 5)", "Financial investments (expenditure group 5)"),
            of("1.3", "1.3. Ajuste de Ordem Bancária", "Investment: adjustment for payment orders of the last day of the month"),
            named("2.1.1", "Aplicações Diretas da União", "Investment proper: spent directly by the Union"),
            named("2.1.1.1", "Obras e instalações", "Investment proper: works and installations"),
            named("2.1.1.2", "Equipamentos e material permanente", "Investment proper: equipment and permanent material"),
            named("2.1.1.3", "Serviços", "Investment proper: services"),
            named("2.1.1.4", "Demais aplicações diretas da União", "Investment proper: other direct spending of the Union"),
            named("2.1.2", "Transferências a Estados/DF", "Investment proper: transfers to states and the Federal District"),
            named("2.1.3", "Transferências a Municípios", "Investment proper: transfers to municipalities"),
            named("2.1.4", "Outras transferências", "Investment proper: other transfers"),
            named("2.2.1", "Despesas com aumento de capital de empresas estatais não dependentes (Participação da União no Capital)", "Financial investments: capital increases of non-dependent state-owned companies"),
            named("2.2.2", "Integralização de Cotas", "Financial investments: shares paid into funds and international organisations"),
            named("2.2.3", "Demais", "Financial investments: other"),
        )
    },
    "Primary expenditure paid by the three branches of the central government (RTN table 1.3)",
    others = Regex("""^(1\.2\.\d+|2\.|2\.[123]|2\.2\.2\.\d) """),
    sums = listOf(
        RtnSum("1. INVESTIMENTO TOTAL (1 + 2 + 3)", listOf("1.1", "1.2", "1.3")),
        RtnSum("1.1 Investimentos (GND 4)", FUNCTIONS.indices.map { "1.1.%02d".format(it + 1) }),
        RtnSum("2.1 Investimentos (GND 4)", (1..4).map { "2.1.$it" }),
        RtnSum("2.1.1 Aplicações Diretas da União", (1..4).map { "2.1.1.$it" }),
        RtnSum("1.2. Inversões Financeiras (GND 5)", (1..3).map { "2.2.$it" }),
    ),
)

private const val RUNNING_COSTS_TOTAL = "CUSTEIO ADMINISTRATIVO (1 + 2 + 3 + 4 + 5 + 6 + 7 + 8 + 9)"

private val RUNNING_COSTS = RtnTable(
    "1.4", listOf("Custeio Administrativo do Governo Central", "Mensal"),
    with(Lines("1.4", "2011-01")) {
        listOf(
            of("total", RUNNING_COSTS_TOTAL, "Administrative running costs"),
            of("1", "1. Serviços de Apoio", "Administrative running costs: support services"),
            of("2", "2. Material de Consumo", "Administrative running costs: consumables"),
            of("3", "3. Tecnologia da Informação e Comunicação", "Administrative running costs: information and communication technology"),
            of("4", "4. Serviços de Comunicação em Geral e Telecomunicações", "Administrative running costs: communication and telecommunications"),
            of("5", "5. Locação e Conservação de Bens Imóveis", "Administrative running costs: rent and upkeep of buildings"),
            of("6", "6. Energia Elétrica e Água", "Administrative running costs: electricity and water"),
            of("7", "7. Locação e Conservação de Bens Móveis", "Administrative running costs: rent and upkeep of equipment and vehicles"),
            of("8", "8. Diárias e Passagens", "Administrative running costs: travel and daily allowances"),
            of("9", "9. Outros Serviços", "Administrative running costs: other services"),
        )
    },
    "Central government (RTN table 1.4)",
    others = Regex("""^\d\.\d\. """),
    sums = listOf(RtnSum(RUNNING_COSTS_TOTAL, (1..9).map { "$it" })),
)

/** Table 1.5 states expenditure when the payment is made ("valor pago"), and 1.1 and 1.2 when the money leaves the Treasury's account. The two differ. */
private val PAID = RtnTable(
    "1.5", listOf("Transferências e despesas primárias do Governo Central apuradas pelo critério de \"valor pago\"", "Mensal"),
    with(Lines("1.5", "2008-01")) {
        listOf(
            named("1.6.1", "Concessão de Recursos Florestais", "Transfers of forest concession revenue"),
            named("1.6.2", "Concurso de Prognóstico", "Transfers of lottery revenue"),
            named("1.6.3", "IOF Ouro", "Transfers of the tax on gold as a financial asset (IOF Ouro)"),
            named("1.6.4", "ITR", "Transfers of the rural land tax (ITR)"),
            named("1.6.5", "Taxa de ocupação, foro e laudêmio", "Transfers of fees for the use of federal land"),
            named("1.6.6", "Outras", "Transfers by revenue sharing: others, such as oil transfer-of-rights auctions"),
            of("2", "2. DESPESA TOTAL", "Total expenditure, amount paid"),
            named("2.2", "Pessoal e Encargos Sociais", "Personnel and social charges, amount paid"),
            named("2.2.1", "Ativo Civil", "Personnel, amount paid: active civil servants"),
            named("2.2.2", "Ativo Militar", "Personnel, amount paid: active military"),
            named("2.2.3", "Aposentadorias e pensões civis", "Personnel, amount paid: civil retirement and survivors' pensions"),
            named("2.2.4", "Reformas e pensões militares", "Personnel, amount paid: military retirement and survivors' pensions"),
            named("2.2.5", "Sentenças e Precatórios", "Personnel, amount paid: court-ordered payments"),
            named("2.2.6", "Outros", "Personnel, amount paid: other"),
        )
    },
    "Central government, by the amount paid (\"valor pago\"), not by cash withdrawn as in tables 1.1 and 1.2 (RTN table 1.5)",
    others = Regex("""^(1\.|1\.[1-6]|1\.2\.\d|2\.1(\.\d)?|2\.3(\.\d+)*|2\.4(\.\d)*) """),
    sums = listOf(RtnSum("1.6 Demais", (1..6).map { "1.6.$it" }), RtnSum("2.2 Pessoal e Encargos Sociais", (1..6).map { "2.2.$it" })),
)

private val ADJUSTED_NET_REVENUE = RtnTable(
    "1.6", listOf("Receita Líquida Ajustada - Lei Complementar 200/2023", "Mensal"),
    with(Lines("1.6", "2021-07")) {
        listOf(
            of("4", "4. RECEITAS PRIMÁRIAS NÃO INCLUÍDAS NA BASE DE CÁLCULO DA RLA DA LC Nº 200/2023 (§2º do art. 5º)", "Primary revenue left out of adjusted net revenue"),
            of(
                "5", "5. TRANSFERÊNCIAS PRIMÁRIAS DECORRENTES DAS RECEITAS PRIMÁRIAS NÃO INCLUÍDAS NA BASE DE CÁLCULO DA RLA DA LC Nº 200/2023 (inciso VI do §2º do art. 5º)",
                "Transfers out of the revenue left out of adjusted net revenue",
            ),
            of("rla", "Receita Líquida Ajustada ( = 3 - 4 + 5)", "Adjusted net revenue (RLA)"),
        )
    },
    "The revenue that limits expenditure growth under the fiscal framework, Complementary Law 200/2023 (RTN table 1.6)",
    others = Regex("""^(1\.|1\.\d|2\.|3\.|4\.\d|5\.\d) """),
    // Line 3, net revenue, is not a series here: table 1.1 has it.
    sums = listOf(RtnSum("3. RECEITA LÍQUIDA (1-2)", listOf("rla", "4"), less = listOf("5"))),
)

/** The main lines of table 1.1 as the Treasury divides them by GDP, and the three below-the-line results that table 1.1 is not read for. */
private val SHARE_OF_GDP = RtnTable(
    "2.1-A", listOf("Resultado Primário do Governo Central", "Anual"),
    run {
        val since = mapOf("1.4.4" to 2001, "4.3.05" to 1999, "4.3.10" to 1999, "4.3.14" to 2005, "4.4.1" to 2008, "4.4.2" to 2008)
        val chosen = listOf(
            "1", "1.1", "1.1.01", "1.1.02", "1.1.03", "1.1.04", "1.1.05", "1.1.06", "1.1.07", "1.3", "1.4", "1.4.2", "1.4.4", "2", "2.1", "3",
            "4", "4.1", "4.2", "4.3", "4.3.01", "4.3.05", "4.3.10", "4.3.14", "4.3.15", "4.4", "4.4.1", "4.4.2", "5",
        )
        val lines = Lines("2.1-A", "1997-01")
        chosen.map { code -> RTN_LINES.single { it.code == code }.let { lines.of(code, it.label, "${it.title}, share of GDP", "${since[code] ?: 1997}-01") } } + listOf(
            lines.of("8", "8. RESULTADO PRIMÁRIO DO GOVERNO CENTRAL - ABAIXO DA LINHA (5 + 6 + 7)", "Primary result of the central government, below the line, share of GDP (positive = surplus)"),
            lines.of("9", "9. JUROS NOMINAIS", "Nominal interest of the central government, share of GDP (negative = expenditure)"),
            lines.of("10", "10. RESULTADO NOMINAL DO GOVERNO CENTRAL (8 + 9)", "Nominal result of the central government, share of GDP (positive = surplus)"),
        )
    },
    "Central government, calendar year, as a fraction of the GDP the Treasury uses (RTN table 2.1-A)",
    RtnKind.YEARLY_SHARE_OF_GDP,
    others = Regex("""^6\.4 """),
    sums = listOf(RtnSum("1. RECEITA TOTAL", listOf("2", "4", "5")), RtnSum("10. RESULTADO NOMINAL DO GOVERNO CENTRAL (8 + 9)", listOf("8", "9"))),
)

/**
 * Every table read, 1.1 first. Left out of the workbook's 26:
 * - 2.1 to 2.5, yearly amounts: each is the plain sum of the months of its monthly table;
 * - 1.1-A to 1.5-A and 1.2-B, constant prices: restated whole every month, and we deflate current prices ourselves;
 * - 2.2-A to 2.5-A, shares of GDP of the details; 3.1 and 3.2, a comparison of the latest month;
 * - 4.1 and 4.2, quarterly, by another methodology (GFSM 2014).
 */
internal val RTN_TABLES = listOf(RTN_PRIMARY_RESULT, DETAIL, INVESTMENT, RUNNING_COSTS, PAID, ADJUSTED_NET_REVENUE, SHARE_OF_GDP)
