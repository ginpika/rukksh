package cc.ginpika.rukksh.ai.memory;

import cc.ginpika.rukksh.ai.core.MemoryExec;
import cc.ginpika.rukksh.ai.core.MemoryIdentity;
import cc.ginpika.rukksh.ai.core.MemoryScopeCtx;
import cc.ginpika.rukksh.ai.memory.store.MemoryCandidateStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryCandidateStore.CandidateRow;
import cc.ginpika.rukksh.ai.memory.store.MemoryItemStore;
import cc.ginpika.rukksh.ai.memory.store.MemoryRevocationStore;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 用户画像服务（memory-v5 §5.4）：把用户画像从「普通共享记忆」独立出来，做成**受保护数据域**。
 *
 * <p>它不是普通 Agent 随时可写的信息库，而是需要证据与规则才能更新的数据域：
 * <ul>
 *   <li>真实对话的自动提炼可学习有期限的软偏好。跨会话指令从候选进入用户审批；</li>
 *   <li>候选经审批（{@link #approve}）方由本服务落为 {@code owner=USER × USER_PROFILE × L1} 的 active 条目；</li>
 *   <li>拒绝（{@link #reject}）与撤销（{@link #revoke}）都写**墓碑**，同指纹不再自动重建。</li>
 * </ul>
 *
 * <p><b>role-play 硬规则</b>：创作类项目（{@code narrative}）产出的画像一律 {@code source_kind=fiction}，
 * 本服务直接拒收——虚构设定永不进用户画像。
 */
@Service
public class UserProfileService {

    private static final Logger log = LoggerFactory.getLogger(UserProfileService.class);

    private final MemoryCandidateStore candidates;
    private final MemoryRevocationStore revocations;
    private final MemoryItemStore items;
    private final MemoryItemEmbeddingWriter embeddings;

    public UserProfileService(MemoryCandidateStore candidates, MemoryRevocationStore revocations,
                              MemoryItemStore items, MemoryItemEmbeddingWriter embeddings) {
        this.candidates = candidates;
        this.revocations = revocations;
        this.items = items;
        this.embeddings = embeddings;
    }

    /**
     * 提交一条画像候选（唯一入口）。命中以下任一即拒收：非画像 scope / 创作来源（fiction）/ 有未解除墓碑。
     *
     * @param exec         产生该信息的执行作用域（决定 source_kind：narrative → fiction）
     * @param scope        profile | directive
     * @param evidenceLevel explicit | repeated | inferred
     * @param evidenceRefs 可验证证据（chat_message.id 数组 JSON）；无证据最多 inferred
     * @return 候选 id；被拒收返回 null
     */
    public Long submit(MemoryExec exec, String scope, String title, String body,
                       String evidenceLevel, String evidenceRefs) {
        return submit(exec, scope, title, body, evidenceLevel, evidenceRefs, null);
    }

    public Long submit(MemoryExec exec, String scope, String title, String body,
                       String evidenceLevel, String evidenceRefs, Long validUntil) {
        if (!MemoryVocabulary.PROFILE_SCOPES.contains(scope)) {
            return null;
        }
        if (MemoryVocabulary.SCOPE_DIRECTIVE.equals(scope) && !MemoryEvidence.hasUserQuote(evidenceRefs)) {
            return null;
        }
        boolean narrative = exec == null || exec.narrative()
                || exec.identityOrInferred() == MemoryIdentity.PROJECT_PREF;
        String sourceKind = exec != null && exec.identityOrInferred() == MemoryIdentity.REAL
                ? MemoryVocabulary.SRC_REAL : MemoryVocabulary.SRC_INFERRED;
        if (narrative) {
            /* 创作类项目：不是「关于现实用户」的信息，不进画像候选（memory-v6 §3.6）；
               这是一次「跨域写入被拦」，计入指标（§17.2）——闸门在干活，但要看得到 */
            MemoryMetrics.crossDomainBlocked();
            log.debug("画像候选拒收（创作来源）：{}", body);
            return null;
        }
        String fp = MemoryVocabulary.fingerprint(MemoryVocabulary.OWNER_USER, null, null,
                MemoryVocabulary.DOMAIN_USER_PROFILE, scope, body);
        if (revocations.blocked(fp)) {
            log.debug("画像候选拒收（存在未解除墓碑）：{}", body);
            return null;
        }
        String level = (MemoryEvidence.count(evidenceRefs) == 0)
                ? MemoryVocabulary.EVIDENCE_INFERRED
                : (evidenceLevel == null ? MemoryVocabulary.EVIDENCE_INFERRED : evidenceLevel);
        long id = candidates.upsertPending(fp, exec == null ? null : exec.userId(), scope, title, body,
                sourceKind, level, evidenceRefs, validUntil);
        log.debug("画像候选已受理：id={} level={}", id, level);
        return id;
    }

    /** Learn a short-lived observation from a verified user quote in personal mode. */
    @org.springframework.transaction.annotation.Transactional
    public Long learnPreference(MemoryExec exec, String title, String body, String evidenceRefs, Long validUntil) {
        return learnPreference(exec, title, body, evidenceRefs, validUntil, null, null);
    }

    /** Learn or renew a soft preference with temporal anchoring, graph triples, salience boost, and repeated promotion. */
    @org.springframework.transaction.annotation.Transactional
    public Long learnPreference(MemoryExec exec, String title, String body, String evidenceRefs, Long validUntil,
                                MemoryTime.Frame time, com.fasterxml.jackson.databind.JsonNode relations) {
        if (exec == null || exec.identityOrInferred() != MemoryIdentity.REAL || body == null || body.isBlank()
                || !MemoryEvidence.hasUserQuote(evidenceRefs)) {
            return null;
        }
        long now = System.currentTimeMillis();
        long observedAt = MemoryEvidence.latestObservation(evidenceRefs);
        long sourceTime = observedAt > 0 ? Math.min(now, observedAt) : now;
        long softExpiry = sourceTime + java.time.Duration.ofDays(30).toMillis();
        long expires = validUntil == null ? softExpiry : Math.min(softExpiry, validUntil);
        if (expires <= now) { return null; }

        String scope = MemoryVocabulary.SCOPE_PROFILE;
        String fingerprint = MemoryVocabulary.fingerprint(MemoryVocabulary.OWNER_USER, null, null,
                MemoryVocabulary.DOMAIN_USER_PROFILE, scope, body);
        if (revocations.blocked(fingerprint)) { return null; }
        return MemoryScopeCtx.run(exec, () -> {
            var existing = items.findByFingerprint(fingerprint).orElse(null);
            if (existing != null) {
                boolean softAuto = MemoryItemStore.SOURCE_AUTO.equals(existing.source())
                        && MemoryVocabulary.SRC_INFERRED.equals(existing.sourceKind());
                if (!softAuto) {
                    return existing.id();
                }
                if (existing.validUntil() == null || existing.validUntil() > now) {
                    // 重复提及同一软偏好：续期 30 天、挂接新证据与三元组、抬升显著性，并在多次印证后提交正式画像候选
                    long renewed = Math.max(existing.validUntil() == null ? expires : existing.validUntil(), expires);
                    double boosted = Math.min(0.95d, Math.max(existing.salience(), 0.55d) + 0.12d);
                    items.renewPreference(existing.id(), renewed, boosted);
                    items.attachEvidence(existing.id(), evidenceRefs);
                    if (relations != null && relations.isArray() && !relations.isEmpty()) {
                        items.attachTriples(existing.id(), relations);
                    }
                    String mergedRefs = MemoryEvidence.merge(existing.sourceRefs(), evidenceRefs);
                    if (MemoryEvidence.count(mergedRefs) >= 2) {
                        submit(exec, scope, title == null || title.isBlank() ? existing.title() : title,
                                body, MemoryVocabulary.EVIDENCE_REPEATED, mergedRefs, null);
                    }
                    return existing.id();
                }
                items.setStatus(existing.id(), MemoryVocabulary.STATUS_EXPIRED);
            }
            long id = items.insertPersonal(
                    new MemoryItemStore.Ownership(exec.userId(), MemoryVocabulary.OWNER_USER,
                            MemoryVocabulary.DOMAIN_USER_PROFILE, MemoryVocabulary.LAYER_L1,
                            null, null, null, null),
                    new MemoryItemStore.Governance(exec.agentOrBuiltin(), MemoryVocabulary.SRC_INFERRED,
                            MemoryVocabulary.EVIDENCE_INFERRED, MemoryVocabulary.RETENTION_NORMAL, MemoryIdentity.REAL),
                    scope, title, body, 0.9, MemoryItemStore.SOURCE_AUTO, expires, evidenceRefs);
            items.updateSalience(id, 0.65d);
            if (time != null) {
                items.setTemporal(id, time);
            }
            if (relations != null && relations.isArray() && !relations.isEmpty()) {
                items.attachTriples(id, relations);
            }
            embeddings.complementAsync(id);
            return id;
        });
    }

    /**
     * 审批候选 → 正式画像（单事务语义：INSERT 条目 + 候选置 approved）。
     * 需通过升级闸门：证据等级 ≠ inferred 且来源非创作。
     */
    @org.springframework.transaction.annotation.Transactional
    public long approve(long candidateId) {
        CandidateRow c = candidates.findById(candidateId)
                .orElseThrow(() -> new IllegalArgumentException("候选不存在：" + candidateId));
        boolean directive = MemoryVocabulary.SCOPE_DIRECTIVE.equals(c.scope());
        MemoryExec actor = MemoryScopeCtx.get();
        if (directive && (actor == null || !actor.human() || actor.identityOrInferred() != MemoryIdentity.REAL)) {
            throw new IllegalStateException("全局规则须由用户在记忆管理中确认");
        }
        if (!"pending".equals(c.status())) {
            throw new IllegalStateException("候选状态非 pending：" + c.status());
        }
        if (items.authorityConflict("USER", null, c.scope(), c.title(), c.body())) {
            throw new IllegalStateException("已存在同名画像，请明确撤销或更新原画像后再批准");
        }
        if (MemoryVocabulary.EVIDENCE_INFERRED.equals(c.evidenceLevel())
                || !"real".equals(c.sourceKind()) || MemoryEvidence.count(c.evidenceRefs()) == 0
                || (c.validUntil() != null && c.validUntil() <= System.currentTimeMillis())
                || revocations.blocked(c.fingerprint())) {
            throw new IllegalStateException("证据不足（inferred），不可升级为正式画像");
        }
        if (directive) {
            var existing = items.findByFingerprint(c.fingerprint()).orElse(null);
            if (existing != null) {
                if (existing.isConfirmedDirective()) {
                    candidates.setStatus(candidateId, "approved");
                    return existing.id();
                }
                items.setStatus(existing.id(), MemoryVocabulary.STATUS_ARCHIVED);
            }
        }
        long itemId = items.insert(
                new MemoryItemStore.Ownership(c.userId(), MemoryVocabulary.OWNER_USER,
                        MemoryVocabulary.DOMAIN_USER_PROFILE, MemoryVocabulary.LAYER_L1,
                        null, null, null, null),
                new MemoryItemStore.Governance(null, c.sourceKind(), c.evidenceLevel(),
                        MemoryVocabulary.RETENTION_LONG,
                        MemoryIdentity.ofSourceKind(c.sourceKind())),
                c.scope(), c.title(), c.body(), 0.9, MemoryItemStore.SOURCE_MANUAL, c.validUntil(), c.evidenceRefs());
        candidates.setStatus(candidateId, "approved");
        embeddings.complementAsync(itemId);
        log.info("画像候选已升级为正式画像：candidate={} item={}", candidateId, itemId);
        return itemId;
    }

    /** 拒绝候选：置 rejected + 写墓碑（同指纹不再自动重建） */
    @org.springframework.transaction.annotation.Transactional
    public int reject(long candidateId, String reason) {
        CandidateRow c = candidates.findById(candidateId)
                .orElseThrow(() -> new IllegalArgumentException("候选不存在：" + candidateId));
        candidates.setStatus(candidateId, "rejected");
        revocations.add(null, c.fingerprint(), reason, false);
        return 1;
    }

    /** 撤销一条正式画像：置 revoked + 写墓碑 */
    @org.springframework.transaction.annotation.Transactional
    public int revoke(long itemId, String reason) {
        MemoryItemStore.ItemRow it = items.findById(itemId)
                .orElseThrow(() -> new IllegalArgumentException("条目不存在：" + itemId));
        items.setStatus(itemId, MemoryVocabulary.STATUS_REVOKED);
        revocations.add(itemId, it.fingerprint(), reason, false);
        return 1;
    }

    /** 解除对某指纹的封锁（用户允许重新学习） */
    public int releaseRelearn(String fingerprint) {
        return revocations.release(fingerprint);
    }

    public List<CandidateRow> pending() {
        return candidates.listByStatus("pending");
    }

    public List<CandidateRow> list(String status) {
        return candidates.listByStatus(status);
    }

    public Optional<CandidateRow> find(long id) {
        return candidates.findById(id);
    }
}
