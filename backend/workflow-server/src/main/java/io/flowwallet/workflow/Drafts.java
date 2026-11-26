package io.flowwallet.workflow;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.annotation.JsonRawValue;

import io.flowwallet.custody.protocol.Base64Url;
import io.flowwallet.custody.protocol.ErrorCode;
import io.flowwallet.custody.protocol.ProtocolException;
import io.flowwallet.custody.protocol.objects.ConfigApproval;
import io.flowwallet.custody.protocol.objects.ConfigVersion;
import io.flowwallet.custody.rules.ConfigChain;
import io.flowwallet.support.ApiException;

/**
 * Brouillons de configuration : modifiables, puis figés, puis approuvés, puis publiés.
 *
 * <ol>
 *   <li><b>EDITING</b> — un administrateur prépare la version suivante ; le contenu est un simple
 *       document de travail, sans valeur.
 *   <li><b>FROZEN</b> — l'auteur signe la version complète dans son navigateur. Elle est jugée
 *       tout de suite par les règles de publication ; à partir de là elle ne change plus, et son
 *       empreinte est ce que les autres administrateurs approuvent.
 *   <li><b>PUBLISHED</b> — le quorum d'approbations atteint, la version est présentée à la
 *       passerelle ; elle n'entre dans la chaîne du serveur que si la passerelle l'accepte.
 *   <li><b>OBSOLETE</b> — une autre version a été publiée entre-temps : celle-ci ne suit plus la
 *       version courante et doit être refaite.
 * </ol>
 *
 * <p>Les méthodes qui changent un brouillon s'excluent l'une l'autre : le serveur de workflows
 * tourne en un seul exemplaire.
 */
@Component
class Drafts {

    /** Une approbation reçue. */
    record ApprovalView(String signer, String envelope) {
    }

    /**
     * Un brouillon, tel que le concepteur le voit.
     *
     * @param content document de travail (JSON), tant que le brouillon est modifiable
     * @param envelope version signée par l'auteur, une fois le brouillon figé
     * @param hash empreinte de cette version : ce que les administrateurs approuvent
     * @param quorum nombre d'approbations exigé par la version courante
     * @param error dernier refus de la passerelle, s'il y en a eu un
     */
    record DraftView(
            long id, String status, String author, @JsonRawValue String content, String envelope, String hash, Integer seq,
            int quorum, List<ApprovalView> approvals, String error) {
    }

    private final JdbcClient jdbc;
    private final ChainStore chains;
    private final Gateway gateway;
    private final Clock clock;

    Drafts(JdbcClient jdbc, ChainStore chains, Gateway gateway, Clock clock) {
        this.jdbc = jdbc;
        this.chains = chains;
        this.gateway = gateway;
        this.clock = clock;
    }

    synchronized DraftView create(String author, String contentJson) {
        chains.requireChain();
        Timestamp now = Timestamp.from(clock.instant());
        long id = jdbc.sql("insert into draft (status, author, content, created_at, updated_at) values ('EDITING', ?, ?, ?, ?) returning id")
                .params(author, contentJson, now, now)
                .query(Long.class)
                .single();
        return get(id);
    }

    synchronized DraftView update(long id, String contentJson) {
        requireStatus(id, "EDITING");
        jdbc.sql("update draft set content = ?, updated_at = ? where id = ?")
                .params(contentJson, Timestamp.from(clock.instant()), id)
                .update();
        return get(id);
    }

    List<DraftView> list() {
        return jdbc.sql("select id from draft order by id desc limit 200").query(Long.class).list().stream().map(this::get).toList();
    }

    DraftView get(long id) {
        List<ApprovalView> approvals = jdbc.sql("select signer, envelope from draft_approval where draft_id = ? order by signer")
                .param(id)
                .query((row, n) -> new ApprovalView(row.getString("signer"), Base64Url.encode(row.getBytes("envelope"))))
                .list();
        int quorum = chains.chain().map(chain -> chain.head().adminQuorum()).orElse(0);
        return jdbc.sql("select * from draft where id = ?")
                .param(id)
                .query((row, n) -> new DraftView(
                        row.getLong("id"),
                        row.getString("status"),
                        row.getString("author"),
                        row.getString("content"),
                        row.getBytes("envelope") == null ? null : Base64Url.encode(row.getBytes("envelope")),
                        row.getString("hash"),
                        (Integer) row.getObject("seq"),
                        quorum,
                        approvals,
                        row.getString("error")))
                .optional()
                .orElseThrow(ApiCodes::draftUnknown);
    }

    /**
     * Fige un brouillon : l'auteur présente la version complète qu'il a signée.
     *
     * @throws ProtocolException si la version n'est pas une suite valable de la version courante
     */
    synchronized DraftView freeze(long id, Caller caller, byte[] configEnvelope) throws ProtocolException {
        requireStatus(id, "EDITING");
        ConfigVersion next = chains.requireChain().checkNext(configEnvelope);
        caller.mustBe(next.signer());
        jdbc.sql("update draft set status = 'FROZEN', envelope = ?, hash = ?, seq = ?, updated_at = ? where id = ?")
                .params(configEnvelope, next.hash(), (int) next.seq(), Timestamp.from(clock.instant()), id)
                .update();
        return get(id);
    }

    /**
     * Reçoit l'approbation d'un administrateur ; publie si le quorum est atteint.
     *
     * @throws ProtocolException si l'approbation est refusée
     */
    synchronized DraftView approve(long id, Caller caller, byte[] approvalEnvelope) throws ProtocolException {
        requireStatus(id, "FROZEN");
        ConfigChain chain = chains.requireChain();
        ConfigVersion next = stillNext(id, chain);
        ConfigApproval approval = chain.checkApproval(next, approvalEnvelope);
        caller.mustBe(approval.signer());
        try {
            jdbc.sql("insert into draft_approval (draft_id, signer, envelope) values (?, ?, ?)")
                    .params(id, approval.signer(), approvalEnvelope)
                    .update();
        } catch (DuplicateKeyException e) {
            throw new ProtocolException(ErrorCode.CFG_APPROVAL_DUPLICATE, approval.signer());
        }
        if (approvalEnvelopes(id).size() >= chain.head().adminQuorum()) {
            publishNow(id);
        }
        return get(id);
    }

    /** Présente de nouveau à la passerelle un brouillon figé qui a son quorum. */
    synchronized DraftView publish(long id) throws ProtocolException {
        requireStatus(id, "FROZEN");
        ConfigChain chain = chains.requireChain();
        stillNext(id, chain);
        if (approvalEnvelopes(id).size() < chain.head().adminQuorum()) {
            throw new ProtocolException(ErrorCode.CFG_QUORUM_NOT_MET);
        }
        publishNow(id);
        return get(id);
    }

    /** La version figée, si elle suit toujours la version courante ; sinon le brouillon devient obsolète. */
    private ConfigVersion stillNext(long id, ConfigChain chain) throws ProtocolException {
        try {
            return chain.checkNext(envelope(id));
        } catch (ProtocolException e) {
            if (e.code() == ErrorCode.CFG_SEQ || e.code() == ErrorCode.CFG_PREV_MISMATCH) {
                setStatus(id, "OBSOLETE", null);
                throw ApiCodes.draftObsolete();
            }
            throw e;
        }
    }

    /**
     * Présente la version à la passerelle. Si elle l'accepte, la version entre dans la chaîne du
     * serveur ; sinon le brouillon reste figé et garde le code du refus.
     */
    private void publishNow(long id) throws ProtocolException {
        byte[] config = envelope(id);
        List<byte[]> approvals = approvalEnvelopes(id);
        try {
            gateway.publish(config, approvals);
        } catch (ApiException refusal) {
            setStatus(id, "FROZEN", refusal.code());
            return;
        }
        chains.append(config, approvals);
        setStatus(id, "PUBLISHED", null);
        // Les autres brouillons figés suivaient l'ancienne version courante.
        jdbc.sql("update draft set status = 'OBSOLETE', updated_at = ? where status = 'FROZEN' and id <> ?")
                .params(Timestamp.from(clock.instant()), id)
                .update();
    }

    /** Brouillons figés que cet administrateur n'a pas encore approuvés. */
    List<Long> awaitingApprovalBy(String admin) {
        return jdbc.sql("""
                        select id from draft d where status = 'FROZEN'
                        and not exists (select 1 from draft_approval a where a.draft_id = d.id and a.signer = ?)
                        order by id""")
                .param(admin)
                .query(Long.class)
                .list();
    }

    private void requireStatus(long id, String expected) {
        if (!expected.equals(get(id).status())) {
            throw ApiCodes.draftState();
        }
    }

    private void setStatus(long id, String status, String error) {
        jdbc.sql("update draft set status = ?, error = ?, updated_at = ? where id = ?")
                .params(status, error, Timestamp.from(clock.instant()), id)
                .update();
    }

    private byte[] envelope(long id) {
        return jdbc.sql("select envelope from draft where id = ?").param(id).query((row, n) -> row.getBytes(1)).single();
    }

    private List<byte[]> approvalEnvelopes(long id) {
        return jdbc.sql("select envelope from draft_approval where draft_id = ? order by signer")
                .param(id)
                .query((row, n) -> row.getBytes(1))
                .list();
    }
}
