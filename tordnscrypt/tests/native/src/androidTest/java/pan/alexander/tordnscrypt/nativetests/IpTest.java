package pan.alexander.tordnscrypt.nativetests;

import android.os.Build;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assume.assumeTrue;

/** Regressions for ip.c. */
@RunWith(AndroidJUnit4.class)
public final class IpTest extends NativeTestSupport {
    @Test public void udpDnsPolicyReceivesValidatedQuestionsForBothFamilies() { check("ipDnsQuery"); }
    @Test public void ownerSlotHintsValidateReusedSlotsAndBoundActiveRefreshWork() { check("uidOwnerSlotHint"); }
    @Test public void activityBatchesShareThrottleClockButKeepInferenceAndWritesFresh() { check("uidActivityBatch"); }
    @Test public void normalizedDnsBatchesSkipDuplicateScanAndPreserveCacheState() { check("uidDnsUniqueUpdates"); }
    @Test public void dnsSlotHintsBoundRefreshWorkAndPreserveFullScanResults() { check("uidDnsSlotHint"); }
    @Test public void sharedDomainWorkStaysBoundedAtFullCacheCapacity() { check("uidDomainWork"); }
    @Test public void unrelatedDnsMappingsDoNotMultiplyOwnerScans() { check("uidRelevantDomainWork"); }
    @Test public void sharedIpDomainsRequireCompleteMatchingOwnerEvidence() { check("uidSharedDomains"); }
    @Test public void domainUidHistoryOutlivesDnsTtlWithoutExtendingOwnership() { check("uidDnsHistory"); }
    @Test public void uidInferencePreservesPolicyWithoutTemporaryLogs() { check("uidInferencePolicy"); }
    @Test public void mtuStays1500AcrossProxyConfigurationsAndPreservesMaximumTunnelReads() { check("proxyMtu"); }
    @Test public void unsupportedIcmpSkipsOwnerLookupPolicyAndForwarding() { check("ipIcmpValidation"); }
    @Test public void domainUidFallbackAppliesPolicyAcrossFamiliesAndOwnerApis() { check("uidDomainPolicy"); }
    @Test public void domainUidConflictsExpireIndependentlyAndRespectExactIpPriority() { check("uidDomainConflict"); }
    @Test public void domainUidMappingOverflowKeepsOriginalDiscardedExpiry() { check("uidDomainCapacity"); }
    @Test public void domainUidClocksCleanupAndContextIsolation() { check("uidDomainClock"); }
    @Test public void legacyUidLookupSkipsDisabledAddressFormatting() { check("uidLazyLogging"); }
    @Test public void destinationUidExcludesCachedProcessOwner() { check("uidDestinationOwnUid"); }
    @Test public void destinationUidRepeatedWritesAvoidScanningAndKeepConflicts() { check("uidDestinationLastSlot"); }
    @Test public void destinationUidExpiredCacheResetsOnReadAndWriteWithoutClearingStorage() { check("uidDestinationIdle"); }
    @Test public void destinationUidEvidenceAndOverflowPauseExpireDuringSuspend() { check("uidDestinationSuspend"); }
    @Test public void inferredUdpOwnerSurvivesFailedRecoveryAfterEvidenceExpires() { check("udpInferredUidFailure"); }
    @Test public void inferredUdpOwnersRecoverAndRecheckPolicyAndRoutes() { check("udpInferredUidRecovery"); }
    @Test public void destinationUidSharesTcpUdpEndpointsForFiveSecondsWithoutRefreshingOnInference() { check("uidDestinationMatch"); }
    @Test public void destinationUidCrossProtocolConflictsExpireIndependentlyIncludingExcludedOwners() { check("uidDestinationConflict"); }
    @Test public void destinationUidOverflowUsesDiscardedOriginalExpiry() { check("uidDestinationOverflow"); }
    @Test public void destinationUidClearsOnClockFailuresAndTeardownAndIsolatesContexts() { check("uidDestinationClock"); }
    @Test public void destinationUidFallbackAppliesPolicyForBothFamiliesAndOwnerApis() { check("uidDestinationPolicy"); }
    @Test public void dnsChecksOwnershipAndPolicyWithAndWithoutForwarding() { check("dnsPolicy"); }
    @Test public void dnsEnforcesCapacityAndRetiresDeniedFlowsInBothModes() { check("dnsPolicyLifecycle"); }
    @Test public void blockedDnsFollowsUnknownOwnerPolicyAndPreservesStoredOwnersOnDenial() { check("dnsBlockedOwnerRecovery"); }
    @Test public void blockedDnsRetainsResolvedOwnersWhenCapacityPostponesReopening() { check("dnsBlockedOwnerCapacity"); }
    @Test public void failedUidLookupsFollowPolicyForTcpUdpDnsAndIcmpInBothFamilies() { check("unknownUidPolicy"); }
    @Test public void deniedIcmpRetainsResolvedOwnersOnlyOnLiveExactUnknownSessions() { check("deniedIcmpUid"); }
    @Test public void existingIcmpFlowsRecoverOwnersAndForwardAtSessionCapacity() { check("icmpCapacity"); }
    @Test public void tcpSynCapacityExemptsOnlyLiveExactRetransmissionsAndFollowsUnknownPolicy() { check("tcpSynCapacity"); }
    @Test public void blockedUdpCanReopenAfterFailedLookupWhenUnknownTrafficIsAllowed() { check("blockedUdpUnknownPolicy"); }
    @Test public void unknownUdpOwnersKeepUnchangedRoutesAndRetryBudgetAcrossReplacements() { check("udpRetryRoutes"); }
    private static void checkLiveProc(String name) {
        assumeTrue("Android 10+ restricts app access to /proc/net; legacy UID lookup is for older devices",
                Build.VERSION.SDK_INT < Build.VERSION_CODES.Q);
        check(name);
    }

    @Test public void liveIpv4TcpProcRestoresSocketOwnerAndCachesIt() { checkLiveProc("uidLiveTcp4"); }
    @Test public void liveIpv6TcpProcRestoresSocketOwnerAndCachesIt() { checkLiveProc("uidLiveTcp6"); }
    @Test public void liveIpv4UdpProcRestoresSocketOwnerAndCachesIt() { checkLiveProc("uidLiveUdp4"); }
    @Test public void liveIpv6UdpProcRestoresSocketOwnerAndCachesIt() { checkLiveProc("uidLiveUdp6"); }
    @Test public void liveIpv4IcmpProcRestoresSocketOwnerAndCachesIt() { checkLiveProc("uidLiveIcmp4"); }
    @Test public void liveIpv6IcmpProcRestoresOwnerOrHandlesMissingTable() { checkLiveProc("uidLiveIcmp6"); }
    @Test public void liveMappedTcpProcRestoresIpv4SocketOwner() { checkLiveProc("uidLiveMappedTcp"); }
    @Test public void liveMappedUdpProcRestoresIpv4SocketOwner() { checkLiveProc("uidLiveMappedUdp"); }
    @Test public void uidRestorationMatchesUnalignedIpv4AddressBits() { check("restoreUidAddresses"); }
    @Test public void uidRestorationMatchesExactIpv4TcpFlow() { check("restoreUidTcp4"); }
    @Test public void uidRestorationMatchesExactIpv6TcpFlow() { check("restoreUidTcp6"); }
    @Test public void uidRestorationMatchesExactIpv4UdpFlow() { check("restoreUidUdp4"); }
    @Test public void uidRestorationMatchesExactIpv6UdpFlow() { check("restoreUidUdp6"); }
    @Test public void uidRestorationRejectsStaleIpv4TcpOwners() { check("restoreUidTcpStates4"); }
    @Test public void uidRestorationRejectsStaleIpv6TcpOwners() { check("restoreUidTcpStates6"); }
    @Test public void uidRestorationRejectsStaleIpv4UdpOwners() { check("restoreUidUdpStates4"); }
    @Test public void uidRestorationRejectsStaleIpv6UdpOwners() { check("restoreUidUdpStates6"); }
    @Test public void ipv4IcmpRestorationUsesNewestIndexedOwner() { check("restoreUidIcmp4"); }
    @Test public void ipv6IcmpRestorationUsesNewestIndexedOwner() { check("restoreUidIcmp6"); }
    @Test public void procUidAddressesDecodeNativeWordsForBothFamilies() { check("uidProcAddresses"); }
    @Test public void ipv4UidLookupSurvivesIpv6ProcErrorsAndPreservesMappedOwners() { check("uidIpv4Fallback"); }
    @Test public void malformedProcUidRowsCloseWithoutCaching() { check("uidProcMalformed"); }
    @Test public void procUidScanRetainsValidMatchesAcrossMalformedAndOverlongRows() { check("uidProcRecovery"); }
    @Test public void procUidWildcardAndDuplicateMatchOrderIsPreserved() { check("uidProcMatchOrder"); }
    @Test public void ipv4LargeUidUpdatesMatchPreviousReplacementPolicy() { check("uidUpdate4"); }
    @Test public void ipv6LargeUidUpdatesMatchPreviousReplacementPolicy() { check("uidUpdate6"); }
    @Test public void uidUpdateScratchFailureFallsBackAndMalformedScanFreesScratch() { check("uidUpdateFallback"); }
    @Test public void uidCacheGrowthFailurePreservesActiveUpdateIndex() { check("uidUpdateGrowthFailure"); }
    @Test public void udpFlowLookupIsSharedAcrossLimitUidPolicyAndForwarding() { check("udpPacketLookup"); }
    @Test public void unknownUdpOwnersRetryWithBackoffAndAFiniteBudget() { check("udpUidRetryBudget"); }
    @Test public void recoveredUdpOwnersReapplyPolicyRoutingAndSafelyRetireOldSockets() { check("udpUidRetryRecovery"); }
    @Test public void udpUidRetryClockFailuresCannotCauseLookupStorms() { check("udpUidRetryClock"); }
    @Test public void blockedUdpUidRetriesAreBoundedAndPreserveKnownBlocks() { check("blockedUdpUidBudget"); }
    @Test public void blockedUdpUidRecoveryRechecksPolicyRoutingAndCapacity() { check("blockedUdpUidRecovery"); }
    @Test public void blockedUdpRecoverySocketFailuresCleanUpAndCanRetry() { check("blockedUdpUidSocketFailure"); }
    @Test public void dnsKeepsForwardingPolicyAndSessionLimitRules() { check("udpDnsLookupPolicy"); }
    @Test public void udpDnsRestoresOnlyLiveExactOwnersBeforePolicyAndRedirect() { check("udpDnsUidRestore"); }
    @Test public void tcpDnsRestoresOnlySameConnectionBeforePolicy() { check("tcpDnsUidRestore"); }
    @Test public void tunnelReadsReuseInputThroughRetriesAndEof() { check("tunBufferReuse"); }
    @Test public void ipv4ChecksumIncludesHeaderOptionsAndPadding() { check("ipChecksumHeader"); }
    @Test public void ipv4UdpChecksumValidationAllowsOmission() { check("ipChecksumUdp4"); }
    @Test public void ipv6UdpChecksumValidationRejectsOmission() { check("ipChecksumUdp6"); }
    @Test public void ipv4TcpChecksumsCoverPseudoHeaderAndPayload() { check("ipChecksumTcp4"); }
    @Test public void ipv6TcpChecksumsCoverPseudoHeaderAndPayload() { check("ipChecksumTcp6"); }
    @Test public void ipv4IcmpChecksumsCoverEchoAndPayload() { check("ipChecksumIcmp4"); }
    @Test public void ipv6IcmpChecksumsCoverPseudoHeaderAndPayload() { check("ipChecksumIcmp6"); }
    @Test public void transportChecksumsExcludeIpv6ExtensionHeaders() { check("ipChecksumExtensions"); }
    @Test public void checksumsUseFinalRouteAndHomeAddresses() { check("ipChecksumRouting"); }
    @Test public void generatedZeroUdpChecksumIsEncodedAsAllOnes() { check("ipChecksumZero"); }
    @Test public void tunnelReadAllocationFailureStopsCleanly() { check("tunAllocationFailure"); }
    @Test public void packetHeaderBounds() { check("memoryPackets"); }
    @Test public void uidLookupClosesMalformedProcFile() { check("uidFileCleanup"); }
    @Test public void uidLookupSurvivesCacheAllocationFailure() { check("uidCacheAllocationFailure"); }
    @Test public void uidCacheRefreshDoesNotDuplicateEntries() { check("uidCacheRefresh"); }
    @Test public void uidCacheRemainsBounded() { check("uidCacheLimit"); }
    @Test public void uidCacheSeparatesProtocolsAndAddressFamilies() { check("uidCacheKeys"); }
    @Test public void uidCacheExpiresUsingWideMonotonicBootTime() { check("uidCacheClock"); }
    @Test public void uidCacheClockFailureBypassesCacheAndRecovers() { check("uidCacheClockFailure"); }
    @Test public void ipv4HeaderOptions() { check("udp4Options"); }
    @Test public void ipv6ExtensionHeaders() { check("udp6Extensions"); }
}
