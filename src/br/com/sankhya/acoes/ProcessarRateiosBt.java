package br.com.sankhya.acoes;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.util.Collection;

import com.sankhya.util.TimeUtils;

import br.com.sankhya.extensions.regrasnegocio.ContextoRegra;
import br.com.sankhya.extensions.regrasnegocio.RegraNegocioJava;
import br.com.sankhya.jape.EntityFacade;
import br.com.sankhya.jape.core.JapeSession;
import br.com.sankhya.jape.dao.JdbcWrapper;
import br.com.sankhya.jape.sql.NativeSql;
import br.com.sankhya.jape.util.FinderWrapper;
import br.com.sankhya.jape.vo.DynamicVO;
import br.com.sankhya.jape.wrapper.JapeFactory;
import br.com.sankhya.jape.wrapper.JapeWrapper;
import br.com.sankhya.modelcore.auth.AuthenticationInfo;
import br.com.sankhya.modelcore.util.DynamicEntityNames;
import br.com.sankhya.modelcore.util.EntityFacadeFactory;

public class ProcessarRateiosBt implements RegraNegocioJava {

	@Override
    public void executa(ContextoRegra contexto) throws Exception {
        BigDecimal nunota = contexto.getNunota();

		processarDespesaRepresentante(nunota);

		// 19/11/2026: o rateio manual virou os botões RatearFinanceiroBt/CancelarRateioBt (Central de Notas). Aqui fica
		// só o automático da NOTA faturada de pedido rateado: o financeiro da nota é gerado do zero no faturamento e
		// não herda o título da 501 do pedido (a provisão da 501 do pedido é baixada pela PROVISAO_FIN).
		ratearNotaFaturada(contexto, nunota);
    }

	private void ratearNotaFaturada(ContextoRegra ctx, BigDecimal nunota) throws Exception {
		if (nunota == null || nunota.compareTo(BigDecimal.ZERO) == 0) {
			return;
		}
		BigDecimal codusu = ctx.getUsuarioLogado();
		if (codusu == null) {
			AuthenticationInfo auth = AuthenticationInfo.getCurrentOrNull();
			codusu = auth != null ? auth.getUserID() : BigDecimal.ZERO;
		}

		JapeSession.SessionHandle hnd = null;
		JdbcWrapper jdbc = null;
		try {
			hnd = JapeSession.open();
			hnd.setFindersMaxRows(-1);
			jdbc = EntityFacadeFactory.getDWFFacade().getJdbcWrapper();
			jdbc.openSession();
			RateioFinanceiroHelper.ratearPelaOrigem(jdbc, nunota, codusu);
		} finally {
			JdbcWrapper.closeSession(jdbc);
			JapeSession.close(hnd);
		}
	}

	private void processarDespesaRepresentante(BigDecimal nunota) throws Exception {

	    JapeSession.SessionHandle hnd = null;
	    JdbcWrapper jdbc = null;
	    NativeSql sql = null;
	    
	    try {
	        hnd = JapeSession.open();
	        EntityFacade facade = EntityFacadeFactory.getDWFFacade();
	        jdbc = facade.getJdbcWrapper();
	        jdbc.openSession(); 

	        BigDecimal vlrNota        = BigDecimal.ZERO;
	        BigDecimal numNota        = BigDecimal.ZERO;
	        BigDecimal percComissao   = BigDecimal.ZERO;
	        BigDecimal percReducao    = BigDecimal.ZERO;
	        BigDecimal codParcRepres  = BigDecimal.ZERO;
	        String debitarCom         = "N";
	        String carteira          = "";
	        Timestamp dhTipOper1600 = null;
	        
            // ===============================
            // DHALTER DA TOP 1600 (CORRETO)
            // ===============================
            sql = new NativeSql(jdbc);
            sql.appendSql(
                "SELECT MAX(DHALTER) DHALTER " +
                "FROM TGFTOP WHERE CODTIPOPER = 1600"
            );

            ResultSet rsTop = sql.executeQuery();
            if (rsTop.next()) {
                dhTipOper1600 = rsTop.getTimestamp("DHALTER");
            }
            NativeSql.releaseResources(sql);

            if (dhTipOper1600 == null) {
                throw new Exception("DHALTER da TOP 1600 não encontrado.");
            }

            sql = new NativeSql(jdbc);
            
	        sql.appendSql(
	            "SELECT CAB.VLRNOTA, CAB.NUMNOTA, CAB.AD_CARTEIRA, CAB.AD_PARCREPRES, " +
	            "       ISNULL(CAB.AD_REDUCPERCCOM,0) AD_REDUCPERCCOM, " +
	            "       ISNULL(PAR.AD_COMVENDA,0) AD_COMVENDA, " +
	            "       ISNULL(PAR.AD_DEBITARCOM,'N') AD_DEBITARCOM " +
	            "FROM TGFCAB CAB " +
	            "JOIN TGFPAR PAR ON PAR.CODPARC = CAB.AD_PARCREPRES " +
	            "WHERE CAB.NUNOTA = ?"
	        );
	        sql.addParameter(nunota);

	        ResultSet rs = sql.executeQuery();

	        if (!rs.next()) {
	            return;
	        }

	        carteira        = rs.getString("AD_CARTEIRA");
	        vlrNota         = rs.getBigDecimal("VLRNOTA");
	        numNota         = rs.getBigDecimal("NUMNOTA");
	        codParcRepres   = rs.getBigDecimal("AD_PARCREPRES");
	        percReducao     = rs.getBigDecimal("AD_REDUCPERCCOM");
	        percComissao    = rs.getBigDecimal("AD_COMVENDA");
	        debitarCom      = rs.getString("AD_DEBITARCOM");

	        if (!"C\\C".equals(carteira)) {
	            return;
	        }

	        if (percReducao.compareTo(BigDecimal.ZERO) > 0) {
	            percComissao = percReducao;
	        }

	        if (percComissao.compareTo(BigDecimal.ZERO) <= 0) {
	            return;
	        }

	        // Idempotência (18/11/2026): a despesa é gravada com a nota em AD_NUNOTAORIG (sem NUNOTA) — a checagem
	        // antiga por NUNOTA nunca achava o título já criado e a regra gerava outra despesa a cada execução.
	        NativeSql check = new NativeSql(jdbc);
	        check.appendSql(
	            "SELECT 1 FROM TGFFIN " +
	            "WHERE (AD_NUNOTAORIG = ? OR NUNOTA = ?) AND CODPARC = ? AND RECDESP = -1 " +
	            "  AND CODTIPOPER = 1600 AND CODNAT = 4040000"
	        );
	        check.addParameter(nunota);
	        check.addParameter(nunota);
	        check.addParameter(codParcRepres);

	        boolean jaExiste;
	        try {
	            jaExiste = check.executeQuery().next();
	        } finally {
	            NativeSql.releaseResources(check);
	        }
	        if (jaExiste) {
	            return;
	        }

	        BigDecimal vlrComissao = vlrNota
	                .multiply(percComissao)
	                .divide(new BigDecimal("100"));

	        BigDecimal vlrDespesa;

	        if ("S".equals(debitarCom)) {
	            vlrDespesa = vlrNota.subtract(vlrComissao);
	        } else {
	            vlrDespesa = vlrNota;
	        }

	        JapeWrapper finDAO = JapeFactory.dao(DynamicEntityNames.FINANCEIRO);

	        finDAO.create()
            	.set("NUMNOTA", numNota != null ? numNota : BigDecimal.ZERO) 
            	.set("CODEMP", BigDecimal.ONE) 
	            .set("CODPARC", codParcRepres)
                .set("CODTIPTIT", BigDecimal.ONE) 
                .set("CODNAT", BigDecimal.valueOf(4040000))
	            .set("RECDESP", BigDecimal.valueOf(-1))
	            .set("VLRDESDOB", vlrDespesa)
                .set("DTNEG", TimeUtils.getNow())
                .set("DTVENC", TimeUtils.getNow())
                .set("DHMOV", TimeUtils.getNow())
	            .set("AD_NUNOTAORIG", nunota)
	            .set("ORIGEM", "E")
                .set("CODTIPOPER", BigDecimal.valueOf(1600))
                .set("DHTIPOPER", dhTipOper1600)
	            .set("HISTORICO", "Despesa representante - carteira C/C")
	            .save();
	        
	    } finally {
	        JdbcWrapper.closeSession(jdbc);
	        JapeSession.close(hnd);
	    }
	}

	
}