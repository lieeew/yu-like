package com.yuyuan.thumb.listener.thumb;

import cn.hutool.core.lang.Pair;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.yuyuan.thumb.listener.thumb.msg.ThumbEvent;
import com.yuyuan.thumb.mapper.BlogMapper;
import com.yuyuan.thumb.model.entity.Thumb;
import com.yuyuan.thumb.service.ThumbService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class ThumbConsumer {
    private static final int MAX_BATCH_SIZE = 1000;

    private final BlogMapper blogMapper;
    private final ThumbService thumbService;
    private final TransactionTemplate transactionTemplate;
    private final Queue<ThumbEvent> eventQueue = new ConcurrentLinkedQueue<>();

    @EventListener
    public void onThumbEvent(ThumbEvent event) {
        if (event != null) {
            eventQueue.offer(event);
        }
    }

    @Scheduled(initialDelay = 1000, fixedDelay = 1000)
    public void flushEvents() {
        while (true) {
            List<ThumbEvent> events = pollBatch();
            if (events.isEmpty()) {
                return;
            }
            try {
                transactionTemplate.executeWithoutResult(status -> processBatch(events));
            } catch (Exception ex) {
                requeue(events);
                log.error("ThumbConsumer processBatch failed, batchSize={}", events.size(), ex);
                return;
            }
        }
    }

    public void processBatch(List<ThumbEvent> events) {
        log.info("ThumbConsumer processBatch: {}", events.size());
        Map<Long, Long> countMap = new ConcurrentHashMap<>();
        List<Thumb> thumbs = new ArrayList<>();

        LambdaQueryWrapper<Thumb> wrapper = new LambdaQueryWrapper<>();
        AtomicReference<Boolean> needRemove = new AtomicReference<>(false);

        Map<Pair<Long, Long>, ThumbEvent> latestEvents = events.stream()
                .filter(Objects::nonNull)
                .collect(Collectors.groupingBy(
                        e -> Pair.of(e.getUserId(), e.getBlogId()),
                        Collectors.collectingAndThen(
                                Collectors.toList(),
                                list -> {
                                    // 按时间升序排序，取最后一个作为最新事件
                                    list.sort(Comparator.comparing(ThumbEvent::getEventTime));
                                    if (list.size() % 2 == 0) {
                                        return null;
                                    }
                                    return list.get(list.size() - 1);
                                }
                        )
                ));

        latestEvents.forEach((userBlogPair, event) -> {
            if (event == null) {
                return;
            }
            ThumbEvent.EventType finalAction = event.getType();

            if (finalAction == ThumbEvent.EventType.INCR) {
                countMap.merge(event.getBlogId(), 1L, Long::sum);
                Thumb thumb = new Thumb();
                thumb.setBlogId(event.getBlogId());
                thumb.setUserId(event.getUserId());
                thumbs.add(thumb);
            } else {
                needRemove.set(true);
                wrapper.or().eq(Thumb::getUserId, event.getUserId()).eq(Thumb::getBlogId, event.getBlogId());
                countMap.merge(event.getBlogId(), -1L, Long::sum);
            }
        });

        // 批量更新数据库
        if (needRemove.get()) {
            thumbService.remove(wrapper);
        }
        batchUpdateBlogs(countMap);
        batchInsertThumbs(thumbs);
    }

    public void batchUpdateBlogs(Map<Long, Long> countMap) {
        if (!countMap.isEmpty()) {
            blogMapper.batchUpdateThumbCount(countMap);
        }
    }

    public void batchInsertThumbs(List<Thumb> thumbs) {
        if (!thumbs.isEmpty()) {
            thumbService.saveBatch(thumbs, 500);
        }
    }

    private List<ThumbEvent> pollBatch() {
        List<ThumbEvent> events = new ArrayList<>(MAX_BATCH_SIZE);
        while (events.size() < MAX_BATCH_SIZE) {
            ThumbEvent event = eventQueue.poll();
            if (event == null) {
                break;
            }
            events.add(event);
        }
        return events;
    }

    private void requeue(List<ThumbEvent> events) {
        events.forEach(eventQueue::offer);
    }
}
