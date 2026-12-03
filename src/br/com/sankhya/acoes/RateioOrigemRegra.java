package br.com.sankhya.acoes;

import java.math.BigDecimal;

import br.com.sankhya.extensions.regrasnegocio.ContextoRegra;
import br.com.sankhya.extensions.regrasnegocio.RegraNegocioJava;
import br.com.sankhya.jape.core.JapeSession;
import br.com.sankhya.jape.dao.JdbcWrapper;
import br.com.sankhya.modelcore.auth.AuthenticationInfo;
import br.com.sankhya.modelcore.util.EntityFacadeFactory;

/**
 * Regra de negócio só de rateio (sem a despesa do representante da ProcessarRateiosBt), para as TOPs do
 * pedido da remessa e da nota de compra: herda o rateio do documento de origem (TGFVAR).
 * Cadeia: pedido de venda (botão) -> nota de venda (ProcessarRateiosBt) -> pedido da remessa (esta regra; provisão,
 * conforme a TOP) -> nota de compra (esta regra; financeiro real). Lógica em RateioFinanceiroHelper.ratearPelaOrigem.
 */
public class RateioOrigemRegra implements RegraNegocioJava {

    @Override
    public void executa(ContextoRegra ctx) throws Exception {
        BigDecimal nunota = ctx.getNunota();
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
}
