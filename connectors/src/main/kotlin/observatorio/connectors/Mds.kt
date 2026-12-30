package observatorio.connectors

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import java.math.BigDecimal
import java.net.URI
import java.time.Duration
import java.time.LocalDate
import java.time.YearMonth
import observatorio.knowledge.Dataset
import observatorio.knowledge.Dimension
import observatorio.knowledge.Distribution
import observatorio.knowledge.Evidence
import observatorio.knowledge.EvidenceClaim
import observatorio.knowledge.Finding
import observatorio.knowledge.Frequency
import observatorio.knowledge.GeographyScheme
import observatorio.knowledge.Indicator
import observatorio.knowledge.Interpreter
import observatorio.knowledge.KNOWLEDGE_ZONE
import observatorio.knowledge.MeasurementUnit
import observatorio.knowledge.ReferencePeriod
import observatorio.knowledge.Series
import observatorio.knowledge.Source
import observatorio.knowledge.Transformation
import observatorio.knowledge.ValueKind
import observatorio.source.AfterPeriodEnds
import observatorio.source.Artifact
import observatorio.source.DatasetDescriptor
import observatorio.source.DistributionDescriptor
import observatorio.source.EveryMonths
import observatorio.source.HistoricalCoverage
import observatorio.source.Interpretation
import observatorio.source.ObservationCandidate
import observatorio.source.RequestGroup
import observatorio.source.RevisionPolicy
import observatorio.source.RevisionScope
import observatorio.source.SeriesDescriptor
import observatorio.source.SourceRequest
import observatorio.source.SourceService
import observatorio.source.StatedCoverage
import observatorio.source.SyncNeed

/*
 * The Bolsa Família and the Cadastro Único, month by month, from VIS DATA 3 of the Ministry of Development and Social
 * Assistance (MDS): https://visdata.mds.gov.br/vis/data3/data-explorer.php
 *
 * VIS DATA sums the municipalities itself: `ag=e` answers every state and `ag=p` the country, each with the whole
 * history of one table. We add nothing. The other service of the Ministry, the Solr index at
 * https://aplicacoes.mds.gov.br/sagi/servicos/misocial, has rows of municipalities only and is not read.
 *
 * A table is named by the token that the catalogue of VIS DATA (`vis/tabelas/busca_metadados_mis2.php`) links to it.
 * The token was the same in two sessions. Nothing says that it lasts, so the answer must name its columns as we know
 * them. Definitions: https://wiki-sagi.mds.gov.br/home/DS/NBF and https://wiki-sagi.mds.gov.br/home/DS/Cad
 */

private val MDS = Source("mds", "MDS", "Ministério do Desenvolvimento e Assistência Social, Família e Combate à Fome", "https://www.gov.br/mds")

private const val EXPLORER = "https://visdata.mds.gov.br/vis/data3/data-explorer.php"

// Neither VIS DATA nor the wiki states a licence.
private val BOLSA_FAMILIA = Dataset("mds-bolsa-familia", "BOLSA_FAMILIA", "Programa Bolsa Família: famílias, valor repassado e valor médio", MDS.id, EXPLORER)
private val CADASTRO = Dataset("mds-cadunico", "CADASTRO_UNICO", "Cadastro Único: famílias e pessoas cadastradas", MDS.id, EXPLORER)

// The same units as in other files, and one code must mean one thing.
private val REAIS = MeasurementUnit("brl", "Reais", "R$")
private val COUNT = MeasurementUnit("count", "Count", "units")

private fun indicator(id: String, name: String, description: String) = Indicator(id, id.uppercase().replace('-', '_'), name, MDS.id, description)

private val BF_FAMILIES = indicator(
    "bolsa-familia-families", "Famílias beneficiárias do Programa Bolsa Família",
    "Distinct families on the programme's payroll of the month",
)
private val BF_AMOUNT = indicator(
    "bolsa-familia-amount", "Valor total repassado às famílias beneficiárias do Programa Bolsa Família",
    "Total paid to the families of the programme in the month, in current reais",
)

/**
 * The wiki says total divided by families. The served figure is that until 2021-10, but from 2023-03 it differs for
 * the country in 39 of 46 months: VIS DATA divides by another count of families, which it does not describe.
 */
private val BF_AVERAGE = indicator(
    "bolsa-familia-average-benefit", "Valor médio do benefício do Programa Bolsa Família",
    "Average paid per family in the month, in current reais, as VIS DATA computes it",
)
private val FAMILIES = indicator(
    "cadunico-families", "Famílias cadastradas no Cadastro Único",
    "Registered families with at least one registered person, in the month",
)
private val PEOPLE = indicator(
    "cadunico-people", "Pessoas cadastradas no Cadastro Único",
    "Registered people of registered families, in the month",
)

/** The limits of the bands in reais and in minimum wages changed over time, and the series carry no sign of it. */
private val FAMILIES_BY_INCOME = indicator(
    "cadunico-families-by-income", "Famílias cadastradas no Cadastro Único, por faixa de renda per capita",
    "Registered families in a band of monthly family income per person, under the limits in force in the month",
)
private val PEOPLE_BY_INCOME = indicator(
    "cadunico-people-by-income", "Pessoas cadastradas no Cadastro Único, por faixa de renda per capita",
    "Registered people of families in a band of monthly family income per person, under the limits in force in the month",
)

/**
 * One column of a table of VIS DATA, under the [header] the answer gives it. Its series are `mds-<slug>`, for the
 * country, and `mds-<slug>-uf<code>`. [from] and [through] are the first and last month that it can have a value.
 */
internal class MdsColumn(
    val header: String,
    val slug: String,
    val externalCode: String,
    val indicator: Indicator,
    val title: String,
    val unit: MeasurementUnit,
    val from: String,
    val through: String? = null,
    val dimensions: List<Dimension> = emptyList(),
)

/**
 * What one request asks for: the tables named by [tokens] and their columns after the geography and the month, in order.
 *
 * VIS DATA sets tables asked for together side by side. We pair the tables of families and of people of the same months,
 * which answered the same values together as apart on 2026-12-30. Tables of different months must not be paired: asked
 * all at once, the columns until 2023-02 came with values up to 2026.
 */
internal class MdsTable(val tokens: List<String>, val columns: List<MdsColumn>)

private fun period(code: String, label: String) = Dimension("programme-period", "observatorio-mds-programme-period", code, label)

private fun band(code: String, label: String) = Dimension("income-band", "observatorio-cadunico-income-band", code, label)

/*
 * The Bolsa Família of Law 10,836/2004 ended in 2021-10. Auxílio Brasil, of Law 14,284/2021, replaced it until 2023-02
 * and is not read. Law 14,601/2023 began a new Bolsa Família in 2023-03. VIS DATA gives each a column of its own.
 * The wiki says the data begin in 2004-02; VIS DATA serves 2004-01 too, and we read it.
 */
private val OLD_LAW = period("2004-2021", "Lei nº 10.836/2004 (até outubro/2021)")
private val NEW_LAW = period("from-2023", "Lei nº 14.601/2023 (a partir de março/2023)")

private fun bolsa(measure: String, header: String, externalCode: String, indicator: Indicator, unit: MeasurementUnit, title: String) = listOf(
    MdsColumn(
        "$header (até outubro/2021)", "bf-$measure-2004-2021", "$externalCode;ate-2021-10", indicator,
        "Bolsa Família (2004 to 2021), $title", unit, "2004-01", "2021-10", listOf(OLD_LAW),
    ),
    MdsColumn(
        "$header (a partir de março/2023)", "bf-$measure", "$externalCode;desde-2023-03", indicator,
        "Bolsa Família (from 2023), $title", unit, "2023-03", null, listOf(NEW_LAW),
    ),
)

private val BOLSA_TABLE = MdsTable(
    listOf(
        "r6JtZJCug7BtxKW25rV%2FfmdhhJFkl21kmK19ZnJ1ZmymaX7KmZO20qfOnJm%2B6IianbSon7SfrrqqkpKcmcuppsK2iKextVi1mpyuwZxNzsmY2F1zyuDAk522pHa2YH9%2BaV6Ekm" +
        "OXbWSEm8GcobZVetufrL%2BrkbbHlNddmMnuslSqvaGmmZ67sliqkseU1rCYmOGuoK%2BtcHXfmrnBnGiS1KjXYK5%2B3q6noWisot6nbY6kksrAlNiscZqif2Rue2JqrGZ9f15Ny8mY" +
        "2F1zv%2BGspbCslKDapm2zo6C8gaHfqZ994LuYXcVwoNqlwLNyk7jNps94bsPcuaehg3Ct7qZwyViQuNSYirSbwultdKmtqJnap7yKdFSJkWWbamSNqH1lY2ipot6nbY6Zk7bXn4qin9" +
        "DgbaKxtKFa3qexb7RovcKf3aJuw9y5p6GDcKDapcCzcmjK1qCNuFTA3MCZXL%2Bdn%2BdZjbucoLbCodl7cIStfWZvdWVtpml%2BdVehv8ahin2Vw9rDoFytoa3eWbvDo5l3xqHOXrCY" +
        "4a6gr61woNqlwLNyaL3Cn92ibpjuwqFfw1ad2qyybq6VvM9TqqqY0NquoquEcmGraX9%2FZF6HjmObZFPR47KiXHCYm%2ByebcWfksWBc8yjks7vsZOiqaJ4qVnBtpybd9Oi36uXhbuv" +
        "mpu%2BoXSzp8K7nJ%2FAxGKqn5m87MGYm66Wp6Vrdm6cmcrGU9iyn8mbsqKgcVWf5ayybqWiw81Tz6uXfviImp20qJ%2B0n666qpKSnJnLqabCtoinsbVYtZqcrsGcTc7JmNhdc8rgwJ" +
        "OdtqR4tmB%2FfmlghJFml21khJvBnKG2VWLcmsCzV6S%2FxqGKfamPsYFnenhVruGeu26pnMzPl5J9lcPaw6B2gqOv5p6%2Ft5pcl9dloHFmia12VKG0qJ%2BZp8K6o028z5eTXZjJ7r" +
        "JUqr2hppmeu7JYqpLHlNawmJjhrqCvrXB135q5wZxoktSo17mBIDW6ma63VZ7eWbOvpPAEzZzLsFO%2F4LuZorGYozzav7eYoHfFooqNpcziv5WpqVV86KXAr1dzuM72F6mcvp6b9%2F" +
        "a1mqzoWbGzV5O4zvYXqZy%2B7m2WobaaoOKcthHYn8DCpoqhon3Lv6Ojupan2lmPvaOguIF5y6r2Cue2lVxwlq484m29rKHMw6XZbGWNrX5dX5b49Oaev71XkbyBmcuq9grntpWvaJef" +
        "556zt5qWGgKl056mfd%2B8VIy6pKHrmrqvV2%2FGzabLXXm%2B6BDhqLGWWqGabb6Yn8vKpYqhmH3orqb%2F76Rpq2l%2FgWBQrcKf2a9T0erBlahop5%2FpmsDBmJHGgfYKsFPD3Lr3" +
        "6bSem%2BxZr7Olkr3KltMA1M%2FkrqdcrKRayau8tamOxMJTrKyf0Nxtep21%2BOfloq5uX47LJNyKrKjR8K%2Bmq3dnaqtqdnGNjsPQpYqxotHcuVSuraWb7KyusqZNGgGmiqOUyj76" +
        "oKWpqFrbnruznZa6yvYLr5y%2B7m2Yq2iFrOigv6%2BkjnejotawlH3BrqH%2F9aGj2ll1r1eduNOn069TweBtoZ26%2BOHoaH9%2BaWCAhInLqaLPm7r35ayeqZmdvG6ZksXGmS3qls" +
        "bqbZiraIWs6KC%2Fr6SOd6Oi1rCUfcGuof%2F1oaPaWXWvq%2FAAgaLfsai%2F7bxjbnhna6Jco6%2BjnMmBoC3ml8bqbZiraJef556zEeSQwNBTzqxTre28m66popuZe7y6qo53p5TX" +
        "AODJ5K5UZKlVqtqrwbepTbvGU9eepSAivGNueGdtorW9ibOp05NjmnBgjax6ZG2cZWqzaX2IZ12xnA%3D%3D",
    ),
    bolsa("families", "Número de famílias beneficiárias do Programa Bolsa Família", "bf_qtd_fam", BF_FAMILIES, COUNT, "beneficiary families") +
        bolsa("amount", "Valor total repassado às famílias beneficiárias do Programa Bolsa Família", "bf_vl", BF_AMOUNT, REAIS, "amount paid") +
        bolsa("average-benefit", "Valor médio do benefício do Programa Bolsa Família", "bf_vl/familias", BF_AVERAGE, REAIS, "average paid per family"),
)

private const val REGISTRY_FROM = "2012-08"

private val TOTALS = MdsTable(
    listOf(
        "oNOclsLerpibuKep3bV%2Bgmhi05Kv2rmg2a19ZW51ZXKmaX6JaV2Jl2Cbb2CNrMmim66Wp9icrrJyk7jNps94mb7nwJl3g5ub5ayyiXKgzM6vuADtyuC%2Fo1y8pK7apW2ynE29wqAt" +
            "6p%2FG3MBUn6mZm%2Bytv6%2BbjsqBodlddr7frqewuqRaPNO7t5qc09Fu5rmvmA%3D%3D",
        "oNOclsLerpibuKep3bV%2Bgmhj05Kv2rmg2a19ZW51ZXKmaX6JaV2Jl2Cbb2CNrMmim7iareyYsK%2BbaL3Cn92ibsPcuaehg3Cg2qXAs3Joytag5ov2F%2Biypqtoqantmrlum5J30Z" +
            "jdsKK%2B7m2XnayWre2rrrKYoHfPooqAlMHcwKiut1X9E6e2saapx5yv5rlu",
    ),
    listOf(
        MdsColumn(
            "Número total de famílias cadastradas no Cadastro Único", "cad-families", "n_fam_cad", FAMILIES,
            "Families registered in the Cadastro Único", COUNT, REGISTRY_FROM,
        ),
        MdsColumn(
            "Número total de pessoas cadastradas no Cadastro Único", "cad-people", "n_pess_cad", PEOPLE,
            "People registered in the Cadastro Único", COUNT, REGISTRY_FROM,
        ),
    ),
)

/*
 * VIS DATA has one table of bands until 2023-02 and another from 2023-03, when the programme's line of poverty replaced
 * the two lines before it. Each table also has the families or people above half a minimum wage, which is a difference
 * that VIS DATA computes; we do not read it.
 */
private val EXTREME_POVERTY = band("extreme-poverty", "Extrema pobreza")
private val POVERTY = band("poverty", "Pobreza")
private val PROGRAMME_POVERTY = band("programme-poverty-line", "Pobreza, segundo a faixa do Programa Bolsa Família")
private val HALF_WAGE = band("up-to-half-minimum-wage", "Até meio salário mínimo")

private fun old(header: String, slug: String, code: String, indicator: Indicator, what: String, band: Dimension) = MdsColumn(
    header, "cad-$slug-2012-2023", code, indicator, "Cadastro Único (until February 2023), $what", COUNT, REGISTRY_FROM, "2023-02", listOf(band),
)

private fun new(header: String, slug: String, code: String, indicator: Indicator, what: String, band: Dimension) = MdsColumn(
    header, "cad-$slug", code, indicator, "Cadastro Único (from March 2023), $what", COUNT, "2023-03", null, listOf(band),
)

/** The column that is not read. A header we expect, so that the table is recognised. */
private fun unread(header: String) = MdsColumn(header, "", "", FAMILIES, "", COUNT, "2012-08")

private val BANDS_OLD = MdsTable(
    listOf(
        "oNOclsLerpibuKep3bV%2Bgmhk05Kv2rmg2a19ZW51ZXKmaX6JaV2JlGCab2CNrMmim66Wp9hphH6WkLjFbtCen9DgiJqdtKiftHSzr6OgvJxu3bKggOmsmp21lGqwaax%2Fa122xJTO" +
            "eJm%2B58CZd66WpuyeiImdjsPUmKV4ptLocKKbrpan2Gx%2Bf5aQuMVu0J6f0OCImp20qJ%2B0dLOvo6C8nG7dsqCA9m6Xq6mhn%2BycsnZ3m7bHlNeclr7feWRlaGJa3KiuupygusZb" +
            "qquSw9y6k295ZpncmrF6Z1Z43m7Qnp%2FQ4IianbSon7R0s6%2BjoLycbt2yoNnMwpWqvJ6e2p2ybpuSd8eU1wDgyeSup1ytolrsosHDmPD%2BJNbZXZfCm7KssLqap9pZvb2Zn7zblI" +
            "qmodDev52wqaha56htkZiRuNSn3KxTIBW7nZ%2B3WIvumrvCoJG4xZiKoZh94a6h%2F%2FWho9qsbbOkTcrKp9%2Be9gQ%2B8KNcrJpa6aivwJynuIGc2LCWz%2BTBla9oo6mZfK6ymK" +
            "DL06KKAM3L5LCjX5mqm%2BettrKYkbyBl89dmb7oEOGosZatmZy8u1efvM%2BXy12jwu1tl524nq7aWbqzpaC4zVPLsfYGm7qZpbdVrdqlEO%2BplsaOoC3qocbovFSltqid66LBr6pN" +
            "xdBTrZ6Xvu7Bpqto%2BNTnorC9Wn7MwqHeppe%2B37JUoK1VoNqmEPujlrjUU82soH3tsqKgqVWq3qttsZidwNWUiqqYy%2B6uoFypmKPmmm2ynE3ExpzZXaa%2B5xDVrrGkZ%2Bb8%2" +
            "BrygmsaLXZRdnMvusKalvJatmae8bnqOu8Km3q%2BifT7noqWrpLbpdMnKs2iJkWWdamOPqH1lkHhldKlph35nhw%3D%3D",
        "oNOclsLerpibuKep3bV%2Bgmhm05Kv2rmg2a19ZW51ZXKmaX6JaV2JlGCab2CNrMmim7iareyYfYVnjLrCl6WjlMnusm%2BiqaGt3nSItJiZysZupbCoyp67k6ytqK3YaYR%2Bll6LkZ" +
            "LNnpeY4a6gr61woNqlwLNyaL3Cn92ibpjuwqFftpSq3qzArWpeiMCWy6Fuw9y5p6GDm5vlrLKJcpO4zabPeG7Q8LpXt2mYqdqlssGakn%2BhocmtmNDurJedrGFqomawvZiZvNSWz2Vz" +
            "y9q9ma%2B7lG2qaqyxmJGDkVyLum7D3LmnoYObm%2BWssolyk7jNps94btDwurCKC%2B%2Bn3qu8bpuSd9GY3bCivu5tl52slq3tq66ymKB3z6KKgJTB3MCorrdV%2FROntrGmTbzOU9" +
            "CeoCAouZ2du1Wf5lnAt6uiuCTaLeCifd%2ByVKHAqazepq5up5y505jknlarPgehobqkWt2ebb6coMrQlN1dlr7frqewupae2qxtvKZNmsKXy7Cnz%2Bpt99a2np3oWbK7V5O4zvYXqZ" +
            "y%2B7m2ZqWioo%2B2urhHe8PrQU86iU83qr6ahwpZdx%2FwHu5yfxoGXz12jwu7Ao527VZ3ana7Bq5%2B4xZTdXaHMm5CVoKmoruuobRHRm8DEooqioH3hrqH%2F9aGj2qxtsaaad9OY" +
            "2KGUfeuyplyrlqrira5um5J3wqct5lPK4LajXLuWpjzav7emWsQk4NimoMybdYSrqqef85pteVdvuMqry12lwumxlWVrg%2F0zprLApk27xlPaoqbQ6q6nXKuWntqswcCYkbjUU9isU6" +
            "DcsZWvvKepmfznvKCQxoGY112ZvugQ4aixlq2ZnLy7V5%2B8z5fLXaPC7W2XnbiertpZrrGgmriBl89doMLkvFSvqaH9Gqu2vWSaGg6h06qih6V3sKyDsbb1dH9%2BaWCEkWWXbWSxq3" +
            "1ubHhvaqmT",
    ),
    listOf(
        old("Quantidade de famílias em situação de extrema pobreza inscritas no Cadastro Único", "families-extreme-poverty", "n_fam_070_cad", FAMILIES_BY_INCOME, "families in extreme poverty", EXTREME_POVERTY),
        old("Quantidade de famílias em situação de pobreza inscritas no Cadastro Único", "families-poverty", "n_fam_070_140_cad", FAMILIES_BY_INCOME, "families in poverty", POVERTY),
        old("Quantidade de famílias com renda per capita mensal até meio salário-mínimo inscritas no Cadastro Único", "families-half-wage", "n_fam_311_cad", FAMILIES_BY_INCOME, "families with up to half a minimum wage per person", HALF_WAGE),
        unread("Quantidade de famílias com renda per capita mensal acima de meio salário-mínimo*** inscritas no Cadastro Único"),
        old("Número de pessoas cadastradas no Cadastro Único em famílias em situação de extrema pobreza", "people-extreme-poverty", "n_pess_070_cad", PEOPLE_BY_INCOME, "people of families in extreme poverty", EXTREME_POVERTY),
        old("Número de pessoas cadastradas no Cadastro Único em famílias em situação de pobreza", "people-poverty", "n_pess_070_140_cad", PEOPLE_BY_INCOME, "people of families in poverty", POVERTY),
        old("Número de pessoas cadastradas no Cadastro Único em famílias com renda per capita de até meio salário-mínimo (Pobreza + Baixa renda)", "people-half-wage", "n_pess_311_cad", PEOPLE_BY_INCOME, "people of families with up to half a minimum wage per person", HALF_WAGE),
        unread("Número de pessoas cadastradas no Cadastro Único em famílias com renda per capita acima de meio salário-mínimo***"),
    ),
)

private val BANDS = MdsTable(
    listOf(
        "oNOclsLerpibuKep3bWChLNe09Gv17llja2AYWx7YmqqdH9%2BaWOEkmWXbWTZ6ayanbWUndqdiLSYmcrGbtCen9DgiG%2BiqaGt3nSIwayaes%2BS0J6gvKuEZJurlp60n666qpKSx5" +
            "TWsJiYtrOVqLuadbSswrtam7bHlNecY5SrrGVweJSd2p2ItJiZysZu0J6f0OCIb6Kpoa3edIjBrJp6z5LQnqC8rIFkm6uWnrSfrrqqkpLHlNawmJi2s5Wou5p1tKzCu1qfvdGWyW5njd" +
            "p%2Fa26Dm5vlrLKJnY7D1JileJm%2B58CZd4Oor%2BZcu62djsTAZptuksDcsW%2BiqaGt3nSzr6OgvJxu0J6f0OCIb6%2B9ol30WrCvqpJ32JvPq1Od6ayanbWUndqdbbeqTcXQp4qr" +
            "qMnnbaikraNa3KiuupygusZbqquSw9y6k5%2BpmWapYm17V5DGwp%2FPsJbCo42im66Wp9hsfn%2BWkLjFX5pmU8LnwJlctqqm5VmyvJtO1JyZy6mmwrazlai7mnW0n666qpKSnKbfqq" +
            "%2BrPgehobqkWu2owa%2BjTbvGU9CeoCAouZ2du1Wd2p2uwaufuMWU3V2hzJuQlaCpqK7rqG0R0ZvAxKKNi%2FYX6LKmq2iZn5mfrrv62sPKlN1dlr7frqewupae2qxtvKZNmsKXy7Cn" +
            "z%2Bpt99a2np3oWbK7V6DA1ajLANogHrxUoK1Vn%2FGtv7OkjnfRosyvmNfccIL%2FAqKf66htspxNvcKgLeqfxtzAVJ%2BpmZvsrb%2Bvm47KgaHZXXa%2B366nsLqkWjzTu7eanHfG" +
            "oIqwnNHwrvfjC9ipmZ2ybqecudOY5J5Wqz4HoaG6pFrdnm20mJoaDp%2FTnqZ93q6YnbuprNqdrsFXm8aBdsuhlNDvv6NcC8%2Bo4py8bpyad9Sc3rKUICIQ16tomZ%2BZqbywqZLRwl" +
            "%2BKsJjE8LuYq2iWWt%2BatsaYTbvQU7qvosTtrqGdaHep5ayubn2OxCTg1qaUh56b9%2Fa1mqzoWbGzV5O4zvYXqZy%2B7m2XnayWre2rrrKYoHfPooqAlMHcwKiut1X9E6e2saZNvM" +
            "5T3aan0twQ2%2F%2FrpFrdnm2wmJbPwlPcoqHB3HdeX5b49Oaev71XkbyBmcuq9grntpWvaJib3ZrAwqmOu8Kmiquifb6umJ27qazoWRDopZa60FPNrKB97bKioKlVqt6rbbGYncDVlI" +
            "qhmH3cwfflaKKf4qhtwZiZGgKl06xgyj76oqW1pFqhibywqZLRwlOVXXW%2B5MWVXLqaqN2adnGF8BHOmNysU8HgbZqdtfjn5aKuwVeQuMWU3bGlvt%2Bup1y2pFq8mrGvqqHJ0FMt16" +
            "HG3rxUn7eiWuueu7KYTcfGpYqglM3kwZVcqZij5pptspxNxMac2V2mvucQ1a6xpGfm%2FPq8oJrGi12UuaOY98mwbnhnbaZpgHtnXquRY6RtY5erfY53",
        "oNOclsLerpibuKep3bWDhLNe09Gv17llja2AYWx7YmqqdH9%2BaWOEkmWXbWTZ6aykobuomdyasYmdjsPUmKWjlMnusm93rpam7J6IiaqixIShya2Y0O6sZHN4lJ3anYi0mJnKxm7Qnp" +
            "%2FQ4Ihvoqmhrd50iMGsmnrPktqiptDafWtsp2ZuqZiwr5tovcKf3aJuw9y5p6GDcKDapcCzcmjK1qCNq5LN4MCnm3lpaticrrJyk7jNps94mb7nwJl3g5ub5ayyiXKgzM5W5V52ns6S" +
            "VJOQeoiZnLyvo5LKxJiSfaG867Knr6doa6qYsK%2BbWYeKYJKgor7nsqefrV1655i9s6qgtpFqmpyWvt95ZGVzmKnapbLBmpJ%2FoaHJrZjQ7qxkc3iUa61prLGYkYORXJN6Y33PlXmK" +
            "aIOPxYVtk4OAnIGW2Z6fwu6wmWSIo5npnsDBlmCIkpLNnpeJq3ZhZKukm%2BWewLGcVZfPktqiptDafWtsp5ib3WV9d2KQxsKfz7CWwqONopu4mq3smH2FZ4yIlWPJoJTBp31dZWh6iL" +
            "1ayomdjsPUmKWjlMnusm93rpam7J6IiaqixIShya2Y0O6sZ215lJ3anYi0mJnKxm7Qnp%2FQ4Ihvoqmhrd50iMGsmnrcVK1%2BhqKbpHyBllWd6Jq5s6qQvIlz2Jyjwu7Ak5%2BpmWap" +
            "Ynqxpo7DxqbNolud6aykobuomaxqfq2ajruNY5N6Y33PlXmKaIOPxYVtk4OAnIGW2Z6fwu6wmWSIo5npnsDBlpC4xV%2BaZmDA6q6gobuYn6F5u62nksrUkp1uZLzerphoeF5avoeRb7" +
            "RovcKf3aJuw9y5p6GDcKDapcCzcmjK1qDmi%2FYX6LKmq2ipqe2auW6bknfRmN2wor7ubZedrJat7auuspigd8%2BiioCUwdzAqK63Vf0Tp7axplClJO3XoqXMm7GZXLiareyorsFXkL" +
            "jFlN2xpb7frqdctqRavJqxr6qhydBTLdehxt68VKG1VaDaphD7o5a41FPPqlPQ5MGpnQvc%2FRyobbKcTbzZp9yioL6bvaOeupq02lybEfGavNOiiqGYfeuyp6%2B3lq2ZnK6ymKDL05" +
            "TOnqZ96bxUf6mZm%2Bytv71X8PHPnM2sU8LobZqdtfjn5aKuwVeSxIGm07Govj7099%2B3VZ7eWb29mZ%2B825SNi%2FYX6LKmq2iZn5mpssGqnLjUU82el77uwaadrJatmae8bnqOu8" +
            "Km3q%2BifT7noqWrpFrepm20mJoaDp%2FTnqZ94LpUr7Gpr9r89BHanHfFmIqtor%2Ftsq6ddFWt3qDCvJucd8JT0J6c1dxtmKtohazooL%2BvpI53o6LWsJR9wa6h%2F%2FWho9pjcJ" +
            "z658TGpdldl8KbvZmvu6Sb7Fmwr5uOytWly6GU0Ju7o1yLlp7arMHApk0a%2B6HToKJ94LpUoqmi%2FSaltq%2BqTbvGU8yenNXcbaahtpmbo2NwnPrnxMal2V2Xwpu9ma%2B7pJvsWb" +
            "Cvm47K1aXLoZTQm7ujXIuWntqswcCmTRr7odOgon3gulSiqaL9JqW2r6pNutCgiq%2BYy9%2BuVKytp1rcmr23q453xZiKnqcgJG2hobGkWuyauRHYn8DQYNcA4MvkuqNccIWp26uyyJ" +
            "hNgoF1y6arvpu%2FmaqslmOchxAIpJLJ0FPOolPN4MCnq6moWtyasa%2BqocnCl8uwU8vqbXedrJat7au8bvrHxcqW2V2YypuzlakL4qbimsBumpzEgaXPq5e%2Bm72ZrmiYm%2Bmiwa" +
            "9XjrrKoMtdl8Kbupmlt1Wt2qUQ76mWxo6gLeqhxui8XmZysaq0tcnKaV2JlGCacGCNrKFkbIJlarNpfahy",
    ),
    listOf(
        new("Número de famílias cadastradas no Cadastro Único em situação de pobreza, segundo a faixa do Programa Bolsa Família*", "families-poverty", "n_fam_140_cad", FAMILIES_BY_INCOME, "families in poverty by the programme's line", PROGRAMME_POVERTY),
        new("Número de famílias cadastradas no Cadastro Único com renda per capita de até meio salário-mínimo (Pobreza + Baixa renda)", "families-half-wage", "n_fam_311_cad", FAMILIES_BY_INCOME, "families with up to half a minimum wage per person", HALF_WAGE),
        unread("Número de famílias cadastradas no Cadastro Único com renda per capita acima de meio salário-mínimo***"),
        new("Número de pessoas cadastradas no Cadastro Único em famílias em situação de pobreza, segundo a faixa do Programa Bolsa Família*", "people-poverty", "n_pess_140_cad", PEOPLE_BY_INCOME, "people of families in poverty by the programme's line", PROGRAMME_POVERTY),
        new("Número de pessoas cadastradas no Cadastro Único em famílias com renda per capita de até meio salário-mínimo (Pobreza + Baixa renda)", "people-half-wage", "n_pess_311_cad", PEOPLE_BY_INCOME, "people of families with up to half a minimum wage per person", HALF_WAGE),
        unread("Número de pessoas cadastradas no Cadastro Único em famílias com renda per capita acima de meio salário-mínimo***"),
    ),
)

/** A level of aggregation: the columns of the answer before those of the table, and the geographies in it. */
private enum class MdsLevel(val parameter: String, val leading: List<String>) {
    STATE("e", listOf("Código", "Unidade Territorial", "Referência")),
    COUNTRY("p", listOf("Referência")),
}

/** One series: a column of a table in one state, or in the country if [state] is null. */
private class MdsSeries(val table: MdsTable, val column: MdsColumn, val state: Pair<String, String>?) {
    val level = if (state == null) MdsLevel.COUNTRY else MdsLevel.STATE
    val id = "mds-" + column.slug + (state?.let { "-uf${it.first}" } ?: "")
    val dimensions = (state?.let { listOf(Dimension.geography(GeographyScheme.STATE, it.first, it.second)) } ?: BRAZIL) + column.dimensions
    val title = column.title + (state?.let { ", ${it.second}" } ?: ", Brazil")
}

private fun seriesOf(tables: List<MdsTable>) = tables.flatMap { table ->
    table.columns.filter { it.slug.isNotEmpty() }.flatMap { column -> (listOf(null) + STATES).map { MdsSeries(table, column, it) } }
}

internal fun mds(url: String = "https://visdata.mds.gov.br/vis/data3/v.php"): PortfolioPart {
    val groups = listOf(
        BOLSA_FAMILIA to listOf(BOLSA_TABLE),
        CADASTRO to listOf(TOTALS, BANDS_OLD, BANDS),
    )
    val distributions = groups.map { (dataset, _) -> Distribution("${dataset.id}-visdata", dataset.id, "VIS DATA 3 tables as JSON", url) }
    val services = groups.zip(distributions) { (dataset, tables), distribution -> MdsService(dataset, distribution, tables) }
    return PortfolioPart(
        sources = listOf(MDS),
        datasets = groups.map { it.first },
        distributions = distributions,
        indicators = groups.flatMap { seriesOf(it.second) }.map { it.column.indicator }.distinct(),
        series = groups.flatMap { (dataset, tables) ->
            seriesOf(tables).map {
                Series(
                    it.id, it.column.externalCode, it.title, it.column.indicator.id, dataset.id, Frequency.MONTHLY, Transformation.NONE,
                    it.column.unit, it.dimensions,
                )
            }
        },
        services = services,
    )
}

private val NUMBER = Regex("-?\\d+(\\.\\d+)?")
private val MONTH = Regex("(\\d{2})/(\\d{4})")

/**
 * One request is one table or pair of tables at one level, with its whole history: at most 0.5 MB on 2026-12-30.
 *
 * - `colunas_ag` names the columns, `data` has a row per geography and month, its values as text or as numbers.
 * - An empty text or null is no value. A column of one law of the Bolsa Família is empty in the months of the other.
 * - A month that had not ended when retrieved is left out: the service already has the current one.
 * - A month with no row, such as 2025-04 of the Cadastro Único, is one the source lacks.
 */
internal class MdsService(dataset: Dataset, private val distribution: Distribution, private val tables: List<MdsTable>) : SourceService {
    override val interpreter = Interpreter("mds-visdata", "1")
    private val series = seriesOf(tables)

    // The source says it publishes in the month after. On 2026-12-30 it already had 2026-12. The range is our estimate.
    override val datasets = listOf(
        DatasetDescriptor(
            dataset, listOf(DistributionDescriptor(distribution)),
            series.map {
                SeriesDescriptor(
                    it.id, distribution.id, EveryMonths.MONTHLY, AfterPeriodEnds(Duration.ZERO, Duration.ofDays(62), KNOWLEDGE_ZONE),
                    HistoricalCoverage(YearMonth.parse(it.column.from).atDay(1), it.column.through?.let { month -> YearMonth.parse(month).atDay(1) }),
                    RevisionPolicy(RevisionScope.Everything, Duration.ofDays(30)), Duration.ofHours(12),
                )
            },
        ),
    )

    private fun address(table: MdsTable, level: MdsLevel) =
        URI("${distribution.url}?${table.tokens.joinToString("&") { "q%5B%5D=$it" }}&wt=json&wt_dsf=1&wt_ctpc=1&saida_dados_sem_formatacao=1&ag=${level.parameter}")

    override fun plan(need: SyncNeed): List<RequestGroup> {
        val wanted = need.seriesIds.toSet()
        return tables.flatMap { table ->
            MdsLevel.entries.mapNotNull { level ->
                val ids = series.filter { it.table === table && it.level == level && it.id in wanted }.map { it.id }
                if (ids.isEmpty()) null else RequestGroup(ids, need.from, need.to, listOf(SourceRequest(distribution.id, address(table, level))))
            }
        }
    }

    override fun interpret(artifacts: List<Artifact>): Interpretation {
        val artifact = artifacts.single()
        val (table, level) = tables.flatMap { table -> MdsLevel.entries.map { table to it } }
            .find { (table, level) -> address(table, level).toString() == artifact.retrieval.requestUrl }
            ?: return unusable("mds.address", artifact, "An answer to a request we do not make")
        val root = try {
            exactJson.readTree(artifact.bytes)
        } catch (_: JsonProcessingException) {
            null
        }
        val rows = root?.path("data")
        if (rows == null || !rows.isArray || rows.isEmpty) return unusable("mds.layout", artifact, "Not a list of rows")
        val headers = root.path("colunas_ag").map { it.path("cabecalho").asText() }
        val expected = level.leading + table.columns.map { it.header }
        if (headers != expected) return unusable("mds.columns", artifact, "Not the columns we know: ${headers.joinToString("; ").take(300)}")

        val retrieved = LocalDate.ofInstant(artifact.retrieval.retrievedAt, KNOWLEDGE_ZONE)
        val seriesAt = series.filter { it.table === table && it.level == level }.associateBy { it.column.slug to it.state?.first }
        val states = STATES.toMap()
        val problems = mutableListOf<Finding>()
        val candidates = mutableListOf<ObservationCandidate>()
        val seen = mutableSetOf<Pair<String?, YearMonth>>()
        for ((i, row) in rows.withIndex()) {
            if (!row.isArray || row.size() != expected.size) return unusable("mds.layout", artifact, "Row $i does not have ${expected.size} cells")
            val state = if (level == MdsLevel.STATE) {
                row[0].asText().also {
                    if (states[it]?.uppercase() != row[1].asText().uppercase()) return unusable("mds.layout", artifact, "Row $i is not of a state we know")
                }
            } else {
                null
            }
            val month = month(row[level.leading.size - 1]) ?: return unusable("mds.layout", artifact, "Row $i has no month")
            if (!seen.add(state to month)) return unusable("mds.duplicate", artifact, "Two rows for ${state ?: "BR"} in $month, the second is row $i")
            if (month.atEndOfMonth() >= retrieved) continue
            table.columns.forEachIndexed { column, described ->
                val found = seriesAt[described.slug to state] ?: return@forEachIndexed
                val locator = "/data/$i/${level.leading.size + column}"
                val cell = row[level.leading.size + column]
                if (cell.isNull || (cell.isTextual && cell.asText().isEmpty())) return@forEachIndexed
                val outside = month < YearMonth.parse(described.from) || described.through?.let { month > YearMonth.parse(it) } == true
                if (outside) {
                    problems += problem("mds.period", artifact, "A value in $month, outside the column's months: $cell", locator, found.id, month.atDay(1))
                } else if (!cell.isNumber && !(cell.isTextual && NUMBER.matches(cell.asText()))) {
                    problems += problem("mds.value", artifact, "Not a number: $cell", locator, found.id, month.atDay(1))
                } else {
                    candidates += ObservationCandidate(
                        found.id, ReferencePeriod.month(month), if (cell.isNumber) cell.decimalValue() else BigDecimal(cell.asText()), ValueKind.OBSERVED,
                        listOf(Evidence(artifact.retrieval.id, EvidenceClaim.OBSERVATION_VALUE, locator)),
                    )
                }
            }
        }
        val covers = candidates.groupBy { it.seriesId }
            .map { (id, found) -> StatedCoverage(id, found.minOf { it.period.start }, found.maxOf { it.period.start }) }
        return Interpretation(candidates, covers, problems)
    }

    private fun month(node: JsonNode): YearMonth? {
        val (month, year) = MONTH.matchEntire(node.asText())?.destructured ?: return null
        return runCatching { YearMonth.of(year.toInt(), month.toInt()) }.getOrNull()
    }
}
