package br.com.sankhya.acoes;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import com.sankhya.util.TimeUtils;

import br.com.sankhya.extensions.actionbutton.AcaoRotinaJava;
import br.com.sankhya.extensions.actionbutton.ContextoAcao;
import br.com.sankhya.jape.EntityFacade;
import br.com.sankhya.jape.core.JapeSession;
import br.com.sankhya.jape.core.JapeSession.SessionHandle;
import br.com.sankhya.jape.dao.JdbcWrapper;
import br.com.sankhya.jape.sql.NativeSql;
import br.com.sankhya.jape.util.JapeSessionContext;
import br.com.sankhya.jape.vo.DynamicVO;
import br.com.sankhya.jape.wrapper.JapeFactory;
import br.com.sankhya.jape.wrapper.JapeWrapper;
import br.com.sankhya.modelcore.MGEModelException;
import br.com.sankhya.modelcore.comercial.CentralFinanceiro;
import br.com.sankhya.modelcore.comercial.impostos.ImpostosHelpper;
import br.com.sankhya.modelcore.util.DynamicEntityNames;
import br.com.sankhya.modelcore.util.EntityFacadeFactory;

class InfoComissao {
    String fabrica;
    Set<String> clientes = new HashSet<>();
    Set<BigDecimal> pedidos = new HashSet<>();
}

public class GerarNotaServico implements AcaoRotinaJava {

    @Override
    public void doAction(ContextoAcao ctx) throws Exception {

        JdbcWrapper jdbc = null;
        NativeSql sql = null;
        SessionHandle hnd = null;

        BigDecimal totalComissaoGTB = BigDecimal.ZERO;
        BigDecimal codParcRepres = null;
        BigDecimal nunota;

        Timestamp dhTipOper1600 = null;
        
        Timestamp dtvenccom = (Timestamp) ctx.getParam("DTVENCCOM");

        BigDecimal codtiptitcom = new BigDecimal(
            ctx.getParam("CODTIPTITCOM").toString()
        );

        String obsCom = (String) ctx.getParam("OBSCOM");
        if (obsCom == null) obsCom = "";

        Map<BigDecimal, BigDecimal> comissaoPorVendedor = new HashMap<>();
        Map<BigDecimal, InfoComissao> infoPorVendedor = new HashMap<>();
        Set<BigDecimal> nufinsOrigem = new HashSet<>();

        try {

            if (ctx.getLinhas() == null || ctx.getLinhas().length == 0) {
                ctx.setMensagemRetorno("Nenhum registro selecionado.");
                return;
            }

            hnd = JapeSession.open();
            hnd.setFindersMaxRows(-1);

            EntityFacade entity = EntityFacadeFactory.getDWFFacade();
            jdbc = entity.getJdbcWrapper();
            jdbc.openSession();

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

            // ===============================
            // CALCULA COMISSÕES
            // ===============================
            
            JapeWrapper finDAO = JapeFactory.dao(DynamicEntityNames.FINANCEIRO);
            StringBuilder nufinsGerados = new StringBuilder();
            
            for (int i = 0; i < ctx.getLinhas().length; i++) {
            	
                BigDecimal nufin = (BigDecimal) ctx.getLinhas()[i].getCampo("NUFIN");
                nufinsOrigem.add(nufin);
                
            	finDAO.prepareToUpdateByPK(nufin)
            	.set("AD_COMISSAOGERADA", "S")
            	.update();

                sql = new NativeSql(jdbc);
                sql.appendSql(
                    "SELECT "+
                    "CAB.NUNOTA ,"+
                    "PARREP.RAZAOSOCIAL AS FABRICA, "+
                    "PAR.NOMEPARC AS CLIENTE, "+
                    "VEN.APELIDO, "+
                    "CAB.AD_PARCREPRES AS CODPARC_REPRES , "+
                    "VEN.CODPARC as CODPARC_VENDEDOR, "+
                    "BASECOM.VLR_COMBASE * (ISNULL(VEN.COMVENDA,0)/100.0) VLR_COMISSAO_VENDEDOR, " +
                    "BASECOM.VLR_COMBASE * ((100.0 - ISNULL(VEN.COMVENDA,0))/100.0) VLR_COMISSAO_GTB " +
                    "FROM TGFCAB CAB " +
                    "JOIN TGFFIN FIN ON FIN.NUNOTA = CAB.NUNOTA " +
                    "JOIN TGFVEN VEN ON VEN.CODVEND = CAB.CODVEND " +
                    "JOIN TGFPAR PAR ON PAR.CODPARC = CAB.CODPARC " +
                    "JOIN TGFPAR PARREP ON PARREP.CODPARC = CAB.AD_PARCREPRES " +
                    "OUTER APPLY ( " +
                    " SELECT TOP 1 LIMFAIXA, REDUCAO FROM AD_CRITDESCCOM " +
                    " WHERE CODPARC = CAB.AD_PARCREPRES " +
                    " AND LIMFAIXA <= ISNULL(CAB.AD_DESCONTOGTB,0) " +
                    " ORDER BY LIMFAIXA DESC ) CRIT " +
                    "OUTER APPLY ( " +
                    " SELECT (CASE WHEN ISNULL(CAB.AD_REDUCPERCCOM,0) > 0 " +
                    " THEN CAB.AD_REDUCPERCCOM " +
                    " ELSE ISNULL((SELECT AD_COMVENDA FROM TGFPAR WHERE CODPARC = CAB.AD_PARCREPRES),0) END) " +
                    " * (1 - ISNULL(CRIT.REDUCAO,0)/100.0) / 100.0 " +
                    " * (CASE WHEN CAB.TIPMOV = 'D' THEN FIN.VLRBAIXA * -1 ELSE FIN.VLRBAIXA END) VLR_COMBASE ) BASECOM " +
                    "WHERE FIN.NUFIN = :NUFIN"
                );

                sql.setNamedParameter("NUFIN", nufin);
                ResultSet rs = sql.executeQuery();

                while (rs.next()) {

                    BigDecimal codVend = rs.getBigDecimal("CODPARC_VENDEDOR");

                    if (codParcRepres == null)
                        codParcRepres = rs.getBigDecimal("CODPARC_REPRES");

                    BigDecimal vlrVend = rs.getBigDecimal("VLR_COMISSAO_VENDEDOR");
                    BigDecimal vlrGTB  = rs.getBigDecimal("VLR_COMISSAO_GTB");

                    totalComissaoGTB = totalComissaoGTB.add(vlrGTB);
                    comissaoPorVendedor.merge(codVend, vlrVend, BigDecimal::add);

                    InfoComissao info = infoPorVendedor.get(codVend);
                    if (info == null) {
                        info = new InfoComissao();
                        info.fabrica = rs.getString("FABRICA");
                        infoPorVendedor.put(codVend, info);
                    }

                    info.clientes.add(rs.getString("CLIENTE"));
                    info.pedidos.add(rs.getBigDecimal("NUNOTA"));
                }

                NativeSql.releaseResources(sql);
            }
            
            String debitarCom = "N";

            sql = new NativeSql(jdbc);
            sql.appendSql(
                "SELECT ISNULL(AD_DEBITARCOM,'N') AD_DEBITARCOM " +
                "FROM TGFPAR WHERE CODPARC = :CODPARC"
            );
            sql.setNamedParameter("CODPARC", codParcRepres);

            ResultSet rsDeb = sql.executeQuery();
            if (rsDeb.next()) {
                debitarCom = rsDeb.getString("AD_DEBITARCOM");
            }
            NativeSql.releaseResources(sql);
            
            boolean notaGerada = false;
            nunota = null;

            if (!"S".equals(debitarCom)) {
            // ===============================
            // GERA NOTA DE SERVIÇO (GTB)
            // ===============================
            JapeSessionContext.putProperty("br.com.sankhya.com.CentralCompraVenda", true);

            JapeWrapper cabDAO = JapeFactory.dao(DynamicEntityNames.CABECALHO_NOTA);

            DynamicVO cabVO = cabDAO.create() .
            		set("NUMNOTA", BigDecimal.ZERO) 
            		.set("CODEMP", BigDecimal.ONE) 
            		.set("CODPARC", codParcRepres) 
            		.set("CODTIPOPER", BigDecimal.valueOf(1122))
            		.set("TIPMOV", "V") 
					.set("CODTIPVENDA", BigDecimal.valueOf(11)) 
					.set("DTNEG", TimeUtils.getNow())
					.set("DTENTSAI", TimeUtils.getNow()) 
					.set("DTMOV", TimeUtils.getNow()) 
					.set("PENDENTE", "S") 
					.set("CODNAT",BigDecimal.valueOf(1010000)) 
					.set("CODCENCUS", BigDecimal.valueOf(102001)) 
					.set("ISSRETIDO", "N")
					.set("TPRETISS", "1") 
					.save();

            nunota = cabVO.asBigDecimal("NUNOTA");
            notaGerada = true;

            JapeWrapper iteDAO = JapeFactory.dao(DynamicEntityNames.ITEM_NOTA);

            iteDAO.create() .set("NUNOTA", nunota)
		            .set("CODPROD", BigDecimal.valueOf(100015))
		            .set("CODVOL", "UN") 
		            .set("QTDNEG", BigDecimal.ONE)
		            .set("VLRUNIT", totalComissaoGTB) 
		            .set("VLRTOT", totalComissaoGTB)
		            .set("PENDENTE", "S") 
		            .set("ATUALESTOQUE", BigDecimal.ZERO) 
		            .set("CODLOCALORIG", BigDecimal.ZERO) 
		            .save();
            
            ImpostosHelpper imp = new ImpostosHelpper();
            imp.setForcarRecalculo(true);
            imp.calcularImpostos(nunota);

            CentralFinanceiro cf = new CentralFinanceiro();
            cf.inicializaNota(nunota);
            cf.refazerFinanceiro();
            
            }

            // ===============================
            // FINANCEIROS DE COMISSÃO
            // ===============================

            for (BigDecimal codVend : comissaoPorVendedor.keySet()) {

                BigDecimal valorComissao = comissaoPorVendedor.get(codVend);
                
                InfoComissao info = infoPorVendedor.get(codVend);

                String historico =
                    "Comissão de vendas\n" +
                    "Fábrica: " + info.fabrica + "\n" +
                    "Clientes: " + String.join(", ", info.clientes) + "\n" +
                    "Pedidos: " + info.pedidos.stream()
                        .map(BigDecimal::toString)
                        .reduce((a, b) -> a + ", " + b)
                        .orElse("") +
                    (obsCom.isEmpty() ? "" : "\nObs: " + obsCom);

                DynamicVO finVO = finDAO.create()
                    .set("NUMNOTA", BigDecimal.ZERO)
                    .set("CODEMP", BigDecimal.ONE) 
                    .set("CODPARC", codVend)
                    .set("CODTIPTIT", codtiptitcom)
                    .set("CODNAT", BigDecimal.valueOf(4010000))
                    .set("RECDESP", BigDecimal.valueOf(-1))
                    .set("VLRDESDOB", valorComissao)
                    .set("DTNEG", TimeUtils.getNow())
                    .set("DTVENC", dtvenccom)
                    .set("DHMOV", TimeUtils.getNow())
                    .set("PROVISAO", "N")
                    .set("CODUSU", ctx.getUsuarioLogado())
                    .set("CODTIPOPER", BigDecimal.valueOf(1600))
                    .set("DHTIPOPER", dhTipOper1600)
                    .set("HISTORICO", historico)
                    .save();

                String resumo =
                    "Vendedor: " + codVend +
                    " | Fábrica: " + info.fabrica +
                    " | Financeiro: " + finVO.asBigDecimal("NUFIN");

                nufinsGerados.append("• ")
                             .append(resumo)
                             .append("<br>");
            }
            
            StringBuilder msg = new StringBuilder();

            if (notaGerada) {
                msg.append("Nota de serviço gerada com sucesso.<br>")
                   .append("Número da nota: ").append(nunota).append("<br><br>");
            } else {
                msg.append("Comissão debitada do representante.<br>")
                   .append("Nota de serviço não foi gerada.<br><br>");
            }

            msg.append("Financeiros de comissão gerados:<br>")
               .append(nufinsGerados.toString());

            ctx.setMensagemRetorno(msg.toString());


        } catch (Exception e) {
            MGEModelException.throwMe(e);
        } finally {
            NativeSql.releaseResources(sql);
            JdbcWrapper.closeSession(jdbc);
            JapeSession.close(hnd);
        }
    }
}
