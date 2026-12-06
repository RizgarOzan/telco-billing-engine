package com.telco.billing.repository;

import com.telco.billing.model.UsageRecord;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UsageRecordRepository extends JpaRepository<UsageRecord, String> {
    List<UsageRecord> findTop50BySubscriberIdOrderByRatedAtDesc(String subscriberId);
}
