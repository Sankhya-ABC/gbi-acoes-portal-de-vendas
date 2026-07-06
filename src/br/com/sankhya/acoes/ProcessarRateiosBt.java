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
import br.com.sankhya.modelcore.util.DynamicEntityNames;
import br.com.sankhya.modelcore.util.EntityFacadeFactory;

public class ProcessarRateiosBt implements RegraNegocioJava {

	@Override
    public void executa(ContextoRegra contexto) throws Exception {
    	Boolean processado  = false;

        BigDecimal nunota = contexto.getNunota();
    		
		processarDespesaRepresentante(nunota);
        
    	processado = validarRateio(contexto, nunota);
    }

	private Boolean validarRateio(ContextoRegra ctx, BigDecimal nunota) 
		throws Exception {
		
		JapeSession.SessionHandle hnd = null;
		JdbcWrapper              jdbc = null;
		
		String        tipmov = "X";
		String    statusNota = "X";  
		BigDecimal prOficial = BigDecimal.ZERO;
		BigDecimal prAlter   = BigDecimal.ZERO;
		String processarRat  = "X";  
		Boolean processado   = false;
		
		StringBuffer sql = new StringBuffer("");
		
		if (nunota.compareTo(BigDecimal.ZERO) == 0){
			return processado;
		}

		try {
			hnd = JapeSession.open();
			EntityFacade entityFacade = EntityFacadeFactory.getDWFFacade();
			jdbc = entityFacade.getJdbcWrapper();
			NativeSql nativeSql = new NativeSql(jdbc);
			ResultSet query;
			
			// Processar o rateio apenas quando os requisitos foram validos
			// - Notas confirmadas [STATUSNOTA = 'L']
			// - Tem que estar preenchido os "% Rep. Oficial" "% Rep. Alternativo"  [AD_PROFICIAL > 0] e/ou [AD_PRALTER > 0]
			// - Tem que estar pendente de rateio [AD_PROCESSARRAT = 'N']
			
			sql = new StringBuffer("");
			
			sql.append(" SELECT CAB.NUNOTA, CAB.TIPMOV, CAB.STATUSNOTA, ISNULL(CAB.AD_PROFICIAL,0) AS AD_PROFICIAL, ISNULL(CAB.AD_PRALTER,0) AS AD_PRALTER, ISNULL(CAB.AD_PROCESSARRAT,'N') AS AD_PROCESSARRAT "); 
			sql.append("   FROM TGFCAB CAB ");
			sql.append("  WHERE CAB.NUNOTA = " + nunota + " ");
			
			query = nativeSql.executeQuery(sql);
			
			while (query.next()) {
				
				tipmov       = query.getString("TIPMOV");
				statusNota   = query.getString("STATUSNOTA");
				prOficial    = query.getBigDecimal("AD_PROFICIAL");
				prAlter      = query.getBigDecimal("AD_PRALTER");
				processarRat = query.getString("AD_PROCESSARRAT");		
				
			}
			
			if (prOficial.compareTo(BigDecimal.ZERO) <= 0 ||
			    prAlter.compareTo(BigDecimal.ZERO) <= 0) {

			    return false;
			}
						
			processado = processarRateio(ctx, nunota, prOficial, prAlter);
			    		
		} finally {
			JdbcWrapper.closeSession(jdbc);
			JapeSession.close(hnd);
		}
		
		return processado;
	}
	
	private Boolean processarRateio(ContextoRegra ctx, BigDecimal nunota, BigDecimal prOficial, BigDecimal prAlter) 
			throws Exception {

		JapeSession.SessionHandle hnd = null;
		JdbcWrapper              jdbc = null;
		
		BigDecimal novoFin          = null;
		BigDecimal nuFin            = null;
		BigDecimal codemp           = new BigDecimal(0);
		BigDecimal codempAlter      = new BigDecimal(0);
		BigDecimal vlrDesdob        = new BigDecimal(0);
		BigDecimal vlrDesdobOficial = new BigDecimal(0);
		BigDecimal vlrDesdobAlter   = new BigDecimal(0);
		
		NativeSql  updateSQL = null;
		
		/*Criando o Rateio - Parceiro Rep. Alternativo (%) - AD_PRALTER */
		try {
			hnd = JapeSession.open();
			EntityFacade dwfFacade = EntityFacadeFactory.getDWFFacade();
			jdbc = dwfFacade.getJdbcWrapper();
			jdbc.openSession();
			
			FinderWrapper finder = new FinderWrapper(DynamicEntityNames.FINANCEIRO, "this.NUNOTA = ?", new Object[] { nunota });
			finder.setOrderBy("NUFIN");
			
			Collection<DynamicVO> colfintemp = dwfFacade.findByDynamicFinderAsVO(finder);
						
			for (DynamicVO fintempVO : colfintemp) {
				
				JapeWrapper finDAO = JapeFactory.dao(DynamicEntityNames.FINANCEIRO);				
				nuFin = fintempVO.asBigDecimalOrZero("NUFIN");
				
				vlrDesdob        = fintempVO.asBigDecimalOrZero("VLRDESDOB");
				vlrDesdobOficial = vlrDesdob.multiply(prOficial).divide(new BigDecimal(100));
				vlrDesdobAlter   = vlrDesdob.multiply(prAlter).divide(new BigDecimal(100));
				codemp           = fintempVO.asBigDecimalOrZero("CODEMP");
				codempAlter      = new BigDecimal(501);
			
				DynamicVO finVO = finDAO.create()	
						.set("CODEMP", codempAlter)
						.set("CODPARC", fintempVO.asBigDecimalOrZero("CODPARC"))
						.set("VLRDESDOB", vlrDesdobAlter)
						.set("DTNEG",  fintempVO.asTimestamp("DTNEG"))
						.set("RECDESP", fintempVO.asBigDecimalOrZero("RECDESP"))
						.set("CODNAT", fintempVO.asBigDecimalOrZero("CODNAT"))
						.set("CODBCO", fintempVO.asBigDecimalOrZero("CODBCO"))
						.set("CODTIPTIT", fintempVO.asBigDecimalOrZero("CODTIPTIT"))
						.set("DTVENC",  fintempVO.asTimestamp("DTVENC"))
						.set("DTVENCINIC",  fintempVO.asTimestamp("DTVENCINIC"))
						.set("DHMOV",  fintempVO.asTimestamp("DHMOV"))
						.set("DTALTER",  fintempVO.asTimestamp("DTALTER"))
						.set("HISTORICO", fintempVO.asString("HISTORICO"))
						.set("PROVISAO", fintempVO.asString("PROVISAO"))
						.set("CODTIPOPER", fintempVO.asBigDecimalOrZero("CODTIPOPER"))	
						.set("CODCENCUS", fintempVO.asBigDecimalOrZero("CODCENCUS"))
						.set("ORIGEM", "E")				
						//.set("CODCTABCOINT", fintempVO.asBigDecimalOrZero("CODCTABCOINT"))
						.set("NUMNOTA", fintempVO.asBigDecimalOrZero("NUMNOTA"))
						.set("NUNOTA", fintempVO.asBigDecimalOrZero("NUNOTA"))
						.set("AD_NUNOTAREP", fintempVO.asBigDecimalOrZero("NUNOTA"))
						.set("CODUSU", fintempVO.asBigDecimalOrZero("CODUSU"))
						.save();
				
				   novoFin = (BigDecimal) finVO.getProperty("NUFIN");
				   
				   if (novoFin.compareTo(BigDecimal.ZERO) == 0){
						throw new Exception("Não foi gerado o financeiro corretamente. Nro Financeiro: "+ novoFin);
				   } 
				   
				   /*Atualiza o Rateio - Parceiro Rep. Oficial (%) - AD_PROFICIAL */
				   	
				   updateSQL = new NativeSql(jdbc);
				   
				   updateSQL.executeUpdate("UPDATE TGFFIN SET VLRDESDOB = "+vlrDesdobOficial+" WHERE CODEMP = "+codemp + " AND NUNOTA = "+nunota+" AND NUFIN = "+nuFin);
				   
				   updateSQL.executeUpdate("UPDATE TGFCAB SET AD_PROCESSARRAT = 'S' WHERE CODEMP = "+codemp + " AND NUNOTA = "+nunota);
			}
			
		} finally {
			JdbcWrapper.closeSession(jdbc);
			JapeSession.close(hnd);
		}			
		
		return true;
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
	            "SELECT CAB.VLRNOTA, CAB.AD_CARTEIRA, CAB.AD_PARCREPRES, " +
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

	        NativeSql check = new NativeSql(jdbc);
	        check.appendSql(
	            "SELECT 1 FROM TGFFIN " +
	            "WHERE NUNOTA = ? AND CODPARC = ? AND RECDESP = -1"
	        );
	        check.addParameter(nunota);
	        check.addParameter(codParcRepres);

	        if (check.executeQuery().next()) {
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
            	.set("NUMNOTA", BigDecimal.ZERO) 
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