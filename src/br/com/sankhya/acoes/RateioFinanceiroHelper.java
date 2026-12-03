package br.com.sankhya.acoes;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;

import com.sankhya.util.TimeUtils;

import br.com.sankhya.extensions.actionbutton.ContextoAcao;
import br.com.sankhya.jape.EntityFacade;
import br.com.sankhya.jape.core.JapeSession;
import br.com.sankhya.jape.core.JapeSession.SessionHandle;
import br.com.sankhya.jape.dao.JdbcWrapper;
import br.com.sankhya.jape.sql.NativeSql;
import br.com.sankhya.jape.vo.DynamicVO;
import br.com.sankhya.jape.wrapper.JapeFactory;
import br.com.sankhya.jape.wrapper.JapeWrapper;
import br.com.sankhya.modelcore.MGEModelException;
import br.com.sankhya.modelcore.util.DynamicEntityNames;
import br.com.sankhya.modelcore.util.EntityFacadeFactory;

/**
 * Rateio do financeiro da nota entre a empresa da nota (rep. oficial) e a empresa 501 (rep. alternativo).
 * Usado pelos botões RatearFinanceiroBt e CancelarRateioBt (Central de Notas).
 *
 * Ratear: para cada título da nota (CODEMP <> 501, sem AD_NUNOTAREP), cria um título na 501 com AD_PRALTER % do
 * valor e reduz o original para AD_PROFICIAL %. Se a nota já estava rateada, desfaz antes (reprocessa).
 * Cancelar: desfaz o rateio (apaga os títulos da 501, devolve o valor cheio ao original) e marca AD_PROCESSARRAT = 'N'.
 *
 * Campos AD_ em TGFFIN:
 *  - AD_VLRORIGRAT  (decimal) no título original: valor antes do rateio.
 *  - AD_NUFINORIGRAT (inteiro) no título da 501: NUFIN do título original de onde saiu.
 * Rateios antigos (feitos pela regra ProcessarRateiosBt, sem esses campos) são desfeitos pareando original × 501
 * pela ordem de NUFIN, que é a ordem em que a regra criava os títulos; valor cheio = reduzido + 501.
 */
class RateioFinanceiroHelper {

    private static final BigDecimal EMP_ALTER = new BigDecimal(501);
    private static final BigDecimal CEM = new BigDecimal(100);

    private RateioFinanceiroHelper() {
    }

    /** Roda o rateio (cancelar = false) ou o cancelamento em cada nota selecionada e monta a mensagem de retorno. */
    static void executarBotao(ContextoAcao ctx, boolean cancelar) throws Exception {
        if (ctx.getLinhas() == null || ctx.getLinhas().length == 0) {
            ctx.setMensagemRetorno("Nenhuma nota selecionada.");
            return;
        }

        SessionHandle hnd = null;
        JdbcWrapper jdbc = null;
        StringBuilder msg = new StringBuilder();
        int ok = 0;

        try {
            hnd = JapeSession.open();
            hnd.setFindersMaxRows(-1);
            EntityFacade facade = EntityFacadeFactory.getDWFFacade();
            jdbc = facade.getJdbcWrapper();
            jdbc.openSession();

            for (int i = 0; i < ctx.getLinhas().length; i++) {
                Object campo = ctx.getLinhas()[i].getCampo("NUNOTA");
                if (campo == null) {
                    continue;
                }
                BigDecimal nunota = new BigDecimal(campo.toString());
                String resultado = cancelar
                        ? cancelar(jdbc, nunota)
                        : ratear(jdbc, nunota, ctx.getUsuarioLogado());
                if (resultado.startsWith("OK ")) {
                    ok++;
                    resultado = resultado.substring(3);
                }
                msg.append("• Nota ").append(nunota).append(": ").append(resultado).append("<br>");
            }

            ctx.setMensagemRetorno((cancelar ? "Rateios cancelados: " : "Notas rateadas: ")
                    + ok + " de " + ctx.getLinhas().length + "<br><br>" + msg);

        } catch (Exception e) {
            MGEModelException.throwMe(e);
        } finally {
            JdbcWrapper.closeSession(jdbc);
            JapeSession.close(hnd);
        }
    }

    /** Retorna "OK <resumo>" quando rateou, ou o motivo de não ter rateado (nada alterado). */
    static String ratear(JdbcWrapper jdbc, BigDecimal nunota, BigDecimal codusu) throws Exception {
        return ratear(jdbc, nunota, codusu, null);
    }

    /**
     * Rateio herdado da origem (regras ProcessarRateiosBt e RateioOrigemRegra), na cadeia
     * pedido de venda -> nota de venda -> pedido da remessa -> nota de compra. Só age quando: o documento não teve o
     * rateio cancelado (AD_PROCESSARRAT = 'N'); veio (TGFVAR) de documento com título na 501; e tem título próprio
     * ainda não rateado (sem AD_VLRORIGRAT) — documento recém-gerado ou financeiro refeito pelo Sankhya.
     * % do próprio documento; vazios, os da origem (se todas as origens tiverem os mesmos), gravados no documento
     * para o próximo da cadeia herdar. Retorna null quando não havia o que fazer.
     */
    static String ratearPelaOrigem(JdbcWrapper jdbc, BigDecimal nunota, BigDecimal codusu) throws Exception {
        NativeSql sql = new NativeSql(jdbc);
        BigDecimal[] prPedido = null;
        boolean temPedidoRateado = false;
        try {
            sql.appendSql("SELECT ISNULL(CAB.AD_PROCESSARRAT,'') AD_PROCESSARRAT, "
                        + "       PED.NUNOTA PEDIDO, ISNULL(PED.AD_PROFICIAL,0) AD_PROFICIAL, ISNULL(PED.AD_PRALTER,0) AD_PRALTER "
                        + "FROM TGFCAB CAB "
                        + "JOIN TGFVAR VAR ON VAR.NUNOTA = CAB.NUNOTA "
                        + "JOIN TGFCAB PED ON PED.NUNOTA = VAR.NUNOTAORIG "
                        + "WHERE CAB.NUNOTA = :NUNOTA "
                        + "  AND EXISTS (SELECT 1 FROM TGFFIN F WHERE F.AD_NUNOTAREP = PED.NUNOTA AND F.CODEMP = 501) "
                        + "GROUP BY CAB.AD_PROCESSARRAT, PED.NUNOTA, PED.AD_PROFICIAL, PED.AD_PRALTER");
            sql.setNamedParameter("NUNOTA", nunota);
            ResultSet rs = sql.executeQuery();
            while (rs.next()) {
                if ("N".equals(rs.getString("AD_PROCESSARRAT"))) {
                    return null;
                }
                BigDecimal[] pr = new BigDecimal[] { rs.getBigDecimal("AD_PROFICIAL"), rs.getBigDecimal("AD_PRALTER") };
                if (!temPedidoRateado) {
                    prPedido = pr;
                } else if (prPedido != null
                        && (prPedido[0].compareTo(pr[0]) != 0 || prPedido[1].compareTo(pr[1]) != 0)) {
                    prPedido = null; // origens com % diferentes: só vale o % do próprio documento
                }
                temPedidoRateado = true;
            }
        } finally {
            NativeSql.releaseResources(sql);
        }
        if (!temPedidoRateado) {
            return null;
        }

        JapeWrapper finDAO = JapeFactory.dao(DynamicEntityNames.FINANCEIRO);
        boolean pendente = false;
        for (DynamicVO orig : buscarOriginais(finDAO, nunota)) {
            if (!temValorOriginal(orig)) {
                pendente = true;
            }
        }
        if (!pendente) {
            return null;
        }
        return ratear(jdbc, nunota, codusu, prPedido);
    }

    /** prPadrao: % usados quando os da nota estão vazios (null = exige os da nota). */
    private static String ratear(JdbcWrapper jdbc, BigDecimal nunota, BigDecimal codusu, BigDecimal[] prPadrao)
            throws Exception {
        BigDecimal[] pr = lerPercentuais(jdbc, nunota);
        if (pr == null) {
            return "nota não encontrada.";
        }
        boolean herdouPercentual = false;
        if (prPadrao != null && (pr[0].compareTo(BigDecimal.ZERO) <= 0 || pr[1].compareTo(BigDecimal.ZERO) <= 0)) {
            pr = prPadrao;
            herdouPercentual = true;
        }
        // TOP com financeiro de provisão (TIPATUALFIN = 'P', ex.: pedido da remessa): o título da 501 nasce como
        // provisão. Nas demais, segue o título original (o Sankhya muda o PROVISAO dele na confirmação).
        boolean topProvisao = topGeraProvisao(jdbc, nunota);
        BigDecimal prOficial = pr[0];
        BigDecimal prAlter = pr[1];
        if (prOficial.compareTo(BigDecimal.ZERO) <= 0 || prAlter.compareTo(BigDecimal.ZERO) <= 0) {
            return "\"% Rep. Oficial\" e \"% Rep. Alternativo\" precisam estar preenchidos.";
        }

        JapeWrapper finDAO = JapeFactory.dao(DynamicEntityNames.FINANCEIRO);
        List<DynamicVO> originais = buscarOriginais(finDAO, nunota);
        List<DynamicVO> rateados = buscarRateados(finDAO, nunota);

        if (originais.isEmpty()) {
            return "nota sem financeiro para ratear.";
        }
        if (temBaixaProvisao(jdbc, nunota)) {
            return MSG_FATURADO;
        }
        String erro = validarBaixas(originais, rateados);
        if (erro == null) {
            erro = desfazer(jdbc, finDAO, originais, rateados);
        }
        if (erro != null) {
            return erro;
        }

        int criados = 0;
        for (DynamicVO orig : originais) {
            BigDecimal nufin = orig.asBigDecimal("NUFIN");
            BigDecimal vlrCheio = lerValor(jdbc, nufin); // já restaurado pelo desfazer
            BigDecimal vlrOficial = vlrCheio.multiply(prOficial).divide(CEM);
            BigDecimal vlrAlter = vlrCheio.multiply(prAlter).divide(CEM);

            DynamicVO novo = finDAO.create()
                    .set("CODEMP", EMP_ALTER)
                    .set("CODPARC", orig.asBigDecimalOrZero("CODPARC"))
                    .set("VLRDESDOB", vlrAlter)
                    .set("DTNEG", orig.asTimestamp("DTNEG"))
                    .set("RECDESP", orig.asBigDecimalOrZero("RECDESP"))
                    .set("CODNAT", orig.asBigDecimalOrZero("CODNAT"))
                    .set("CODBCO", orig.asBigDecimalOrZero("CODBCO"))
                    .set("CODTIPTIT", orig.asBigDecimalOrZero("CODTIPTIT"))
                    .set("DTVENC", orig.asTimestamp("DTVENC"))
                    .set("DTVENCINIC", orig.asTimestamp("DTVENCINIC"))
                    .set("DHMOV", TimeUtils.getNow())
                    .set("DTALTER", TimeUtils.getNow())
                    .set("HISTORICO", orig.asString("HISTORICO"))
                    .set("PROVISAO", topProvisao ? "S" : orig.asString("PROVISAO"))
                    .set("CODTIPOPER", orig.asBigDecimalOrZero("CODTIPOPER"))
                    .set("CODCENCUS", orig.asBigDecimalOrZero("CODCENCUS"))
                    .set("DESDOBRAMENTO", orig.getProperty("DESDOBRAMENTO"))
                    .set("DHTIPOPER", orig.getProperty("DHTIPOPER"))
                    .set("CODVEND", orig.getProperty("CODVEND"))
                    .set("ORIGEM", "E")
                    .set("NUMNOTA", orig.asBigDecimalOrZero("NUMNOTA"))
                    .set("NUNOTA", nunota)
                    .set("AD_NUNOTAREP", nunota)
                    .set("AD_NUFINORIGRAT", nufin)
                    .set("CODUSU", codusu)
                    .save();

            BigDecimal novoFin = novo.asBigDecimal("NUFIN");
            if (novoFin == null || novoFin.compareTo(BigDecimal.ZERO) == 0) {
                throw new Exception("Nota " + nunota + ": não foi gerado o financeiro na empresa 501.");
            }
            criados++;

            NativeSql upd = new NativeSql(jdbc);
            try {
                upd.appendSql("UPDATE TGFFIN SET VLRDESDOB = :VLR, AD_VLRORIGRAT = :ORIG WHERE NUFIN = :NUFIN");
                upd.setNamedParameter("VLR", vlrOficial);
                upd.setNamedParameter("ORIG", vlrCheio);
                upd.setNamedParameter("NUFIN", nufin);
                upd.executeUpdate();
            } finally {
                NativeSql.releaseResources(upd);
            }
        }

        marcarNota(jdbc, nunota, "S");
        if (herdouPercentual) {
            gravarPercentuais(jdbc, nunota, prOficial, prAlter);
        }

        return "OK " + criados + " título(s) gerado(s) na 501"
             + (rateados.isEmpty() ? "." : " (reprocessado; " + rateados.size() + " título(s) anterior(es) removido(s)).");
    }

    /** Retorna "OK <resumo>" quando cancelou, ou o motivo de não ter cancelado (nada alterado). */
    static String cancelar(JdbcWrapper jdbc, BigDecimal nunota) throws Exception {
        JapeWrapper finDAO = JapeFactory.dao(DynamicEntityNames.FINANCEIRO);
        List<DynamicVO> originais = buscarOriginais(finDAO, nunota);
        List<DynamicVO> rateados = buscarRateados(finDAO, nunota);

        boolean temValorGuardado = false;
        for (DynamicVO orig : originais) {
            if (temValorOriginal(orig)) {
                temValorGuardado = true;
            }
        }
        if (rateados.isEmpty() && !temValorGuardado) {
            return "nota não está rateada.";
        }
        if (temBaixaProvisao(jdbc, nunota)) {
            return MSG_FATURADO;
        }

        String erro = validarBaixas(originais, rateados);
        if (erro == null) {
            erro = desfazer(jdbc, finDAO, originais, rateados);
        }
        if (erro != null) {
            return erro;
        }

        marcarNota(jdbc, nunota, "N");
        return "OK rateio cancelado; " + rateados.size() + " título(s) da 501 removido(s).";
    }

    private static boolean topGeraProvisao(JdbcWrapper jdbc, BigDecimal nunota) throws Exception {
        NativeSql sql = new NativeSql(jdbc);
        try {
            sql.appendSql("SELECT T.TIPATUALFIN FROM TGFCAB C "
                        + "JOIN TGFTOP T ON T.CODTIPOPER = C.CODTIPOPER AND T.DHALTER = C.DHTIPOPER "
                        + "WHERE C.NUNOTA = :NUNOTA");
            sql.setNamedParameter("NUNOTA", nunota);
            ResultSet rs = sql.executeQuery();
            return rs.next() && "P".equals(rs.getString("TIPATUALFIN"));
        } finally {
            NativeSql.releaseResources(sql);
        }
    }

    private static void gravarPercentuais(JdbcWrapper jdbc, BigDecimal nunota, BigDecimal prOficial,
                                          BigDecimal prAlter) throws Exception {
        NativeSql upd = new NativeSql(jdbc);
        try {
            upd.appendSql("UPDATE TGFCAB SET AD_PROFICIAL = :PO, AD_PRALTER = :PA WHERE NUNOTA = :NUNOTA");
            upd.setNamedParameter("PO", prOficial);
            upd.setNamedParameter("PA", prAlter);
            upd.setNamedParameter("NUNOTA", nunota);
            upd.executeUpdate();
        } finally {
            NativeSql.releaseResources(upd);
        }
    }

    private static BigDecimal[] lerPercentuais(JdbcWrapper jdbc, BigDecimal nunota) throws Exception {
        NativeSql sql = new NativeSql(jdbc);
        try {
            sql.appendSql("SELECT ISNULL(AD_PROFICIAL,0) AD_PROFICIAL, ISNULL(AD_PRALTER,0) AD_PRALTER "
                        + "FROM TGFCAB WHERE NUNOTA = :NUNOTA");
            sql.setNamedParameter("NUNOTA", nunota);
            ResultSet rs = sql.executeQuery();
            if (!rs.next()) {
                return null;
            }
            return new BigDecimal[] { rs.getBigDecimal("AD_PROFICIAL"), rs.getBigDecimal("AD_PRALTER") };
        } finally {
            NativeSql.releaseResources(sql);
        }
    }

    private static List<DynamicVO> buscarOriginais(JapeWrapper finDAO, BigDecimal nunota) throws Exception {
        return new ArrayList<DynamicVO>(finDAO.findAndOrderBy(
                "this.NUNOTA = ? AND this.NUFIN > 0 AND this.CODEMP <> 501 AND (this.AD_NUNOTAREP IS NULL OR this.AD_NUNOTAREP = 0)",
                "this.NUFIN", nunota));
    }

    /**
     * Pedido com baixa de provisão: a PROVISAO_FIN (faturamento parcial) criou TGFFIN com NUFIN negativo = parte já
     * entregue, inclusive do título da 501, e reduziu os positivos. Mexer nos títulos aí desmonta a conta dela.
     */
    private static boolean temBaixaProvisao(JdbcWrapper jdbc, BigDecimal nunota) throws Exception {
        NativeSql sql = new NativeSql(jdbc);
        try {
            sql.appendSql("SELECT COUNT(1) QTD FROM TGFFIN WHERE NUNOTA = :NUNOTA AND NUFIN < 0");
            sql.setNamedParameter("NUNOTA", nunota);
            ResultSet rs = sql.executeQuery();
            return rs.next() && rs.getInt("QTD") > 0;
        } finally {
            NativeSql.releaseResources(sql);
        }
    }

    private static final String MSG_FATURADO =
            "pedido já faturado parcialmente (provisão baixada pelo Sankhya); o rateio não pode mais ser alterado.";

    private static List<DynamicVO> buscarRateados(JapeWrapper finDAO, BigDecimal nunota) throws Exception {
        return new ArrayList<DynamicVO>(finDAO.findAndOrderBy(
                "this.AD_NUNOTAREP = ? AND this.CODEMP = 501", "this.NUFIN", nunota));
    }

    /** Título baixado não pode mudar de valor nem ser apagado. */
    private static String validarBaixas(List<DynamicVO> originais, List<DynamicVO> rateados) {
        for (DynamicVO fin : originais) {
            if (fin.getProperty("DHBAIXA") != null) {
                return "título " + fin.asBigDecimal("NUFIN") + " já baixado; estorne a baixa antes.";
            }
        }
        for (DynamicVO fin : rateados) {
            if (fin.getProperty("DHBAIXA") != null) {
                return "título " + fin.asBigDecimal("NUFIN") + " da empresa 501 já baixado; estorne a baixa antes.";
            }
        }
        return null;
    }

    private static boolean temValorOriginal(DynamicVO orig) {
        BigDecimal v = orig.asBigDecimal("AD_VLRORIGRAT");
        return v != null && v.compareTo(BigDecimal.ZERO) > 0;
    }

    /**
     * Devolve o valor cheio aos originais e apaga os títulos da 501. Retorna mensagem de erro (nada alterado) ou null.
     */
    private static String desfazer(JdbcWrapper jdbc, JapeWrapper finDAO, List<DynamicVO> originais,
                                   List<DynamicVO> rateados) throws Exception {
        boolean legado = false;
        for (DynamicVO r : rateados) {
            if (r.asBigDecimal("AD_NUFINORIGRAT") == null) {
                legado = true;
            }
        }

        if (!legado) {
            // Rateio feito pelo botão: o original guarda o valor cheio em AD_VLRORIGRAT.
            // Original sem o campo = título gerado de novo pela nota depois do rateio (já está cheio).
            for (DynamicVO orig : originais) {
                if (temValorOriginal(orig)) {
                    gravarValorOriginal(jdbc, orig.asBigDecimal("NUFIN"), orig.asBigDecimal("AD_VLRORIGRAT"));
                }
            }
        } else {
            // Rateio da regra antiga: um título na 501 por original, criados na mesma ordem e depois deles.
            // Se não der para parear com segurança, não mexe em nada.
            if (rateados.size() != originais.size()) {
                return "rateio antigo com " + rateados.size() + " título(s) na 501 para " + originais.size()
                     + " título(s) da nota; não dá para desfazer com segurança. Ajuste manualmente.";
            }
            for (int i = 0; i < originais.size(); i++) {
                BigDecimal nufinOrig = originais.get(i).asBigDecimal("NUFIN");
                BigDecimal nufin501 = rateados.get(i).asBigDecimal("NUFIN");
                if (nufin501.compareTo(nufinOrig) <= 0) {
                    return "o título " + nufinOrig + " foi gerado depois do rateio antigo (título 501 " + nufin501
                         + "); não dá para desfazer com segurança. Ajuste manualmente.";
                }
            }
            for (int i = 0; i < originais.size(); i++) {
                DynamicVO orig = originais.get(i);
                BigDecimal cheio = orig.asBigDecimalOrZero("VLRDESDOB")
                        .add(rateados.get(i).asBigDecimalOrZero("VLRDESDOB"));
                gravarValorOriginal(jdbc, orig.asBigDecimal("NUFIN"), cheio);
            }
        }

        for (DynamicVO r : rateados) {
            finDAO.delete(r.asBigDecimal("NUFIN"));
        }
        return null;
    }

    private static void gravarValorOriginal(JdbcWrapper jdbc, BigDecimal nufin, BigDecimal valor) throws Exception {
        NativeSql upd = new NativeSql(jdbc);
        try {
            upd.appendSql("UPDATE TGFFIN SET VLRDESDOB = :VLR, AD_VLRORIGRAT = NULL WHERE NUFIN = :NUFIN");
            upd.setNamedParameter("VLR", valor);
            upd.setNamedParameter("NUFIN", nufin);
            upd.executeUpdate();
        } finally {
            NativeSql.releaseResources(upd);
        }
    }

    private static void marcarNota(JdbcWrapper jdbc, BigDecimal nunota, String processado) throws Exception {
        NativeSql upd = new NativeSql(jdbc);
        try {
            upd.appendSql("UPDATE TGFCAB SET AD_PROCESSARRAT = :P WHERE NUNOTA = :NUNOTA");
            upd.setNamedParameter("P", processado);
            upd.setNamedParameter("NUNOTA", nunota);
            upd.executeUpdate();
        } finally {
            NativeSql.releaseResources(upd);
        }
    }

    private static BigDecimal lerValor(JdbcWrapper jdbc, BigDecimal nufin) throws Exception {
        NativeSql sql = new NativeSql(jdbc);
        try {
            sql.appendSql("SELECT VLRDESDOB FROM TGFFIN WHERE NUFIN = :NUFIN");
            sql.setNamedParameter("NUFIN", nufin);
            ResultSet rs = sql.executeQuery();
            return rs.next() && rs.getBigDecimal("VLRDESDOB") != null ? rs.getBigDecimal("VLRDESDOB") : BigDecimal.ZERO;
        } finally {
            NativeSql.releaseResources(sql);
        }
    }
}
