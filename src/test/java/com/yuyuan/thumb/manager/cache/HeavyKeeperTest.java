package com.yuyuan.thumb.manager.cache;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class HeavyKeeperTest {

    private HeavyKeeper keeper;

    @BeforeEach
    void setUp() {
        keeper = new HeavyKeeper(8, 256, 4, 0.9, 1);
    }

    @Test
    void addAccumulatesTotal() {
        keeper.add("x", 3);
        keeper.add("y", 7);
        assertThat(keeper.total()).isEqualTo(10);
    }

    @Test
    void belowMinCountIsNotHotAndSkipsHeap() {
        HeavyKeeper strict = new HeavyKeeper(8, 256, 4, 0.9, 100);
        AddResult r = strict.add("low", 5);
        assertThat(r.isHotKey()).isFalse();
        assertThat(r.getCurrentKey()).isNull();
        assertThat(strict.list()).isEmpty();
        assertThat(strict.total()).isEqualTo(5);
    }

    @Test
    void singleKeyBecomesHotAndAppearsInList() {
        AddResult r = keeper.add("hot", 50);
        assertThat(r.isHotKey()).isTrue();
        assertThat(r.getCurrentKey()).isEqualTo("hot");
        List<Item> top = keeper.list();
        assertThat(top).hasSize(1);
        assertThat(top.getFirst().key()).isEqualTo("hot");
        assertThat(top.getFirst().count()).isEqualTo(50);
    }

    @Test
    void listIsSortedByCountDescending() {
        keeper.add("a", 30);
        keeper.add("b", 80);
        keeper.add("c", 50);
        List<Item> top = keeper.list();
        assertThat(top).extracting(Item::key).containsExactly("b", "c", "a");
        assertThat(top).extracting(Item::count).containsExactly(80, 50, 30);
    }

    @Test
    void repeatedAddSameKeyUpdatesCount() {
        keeper.add("k", 20);
        keeper.add("k", 15);
        Item item = keeper.list().stream().filter(i -> i.key().equals("k")).findFirst().orElseThrow();
        assertThat(item.count()).isEqualTo(35);
    }

    @Test
    void evictionPutsExpelledIntoQueue() throws InterruptedException {
        HeavyKeeper smallK = new HeavyKeeper(1, 256, 4, 0.9, 1);
        smallK.add("first", 100);
        assertThat(smallK.list()).hasSize(1);

        AddResult second = smallK.add("second", 200);
        assertThat(second.isHotKey()).isTrue();
        assertThat(second.getExpelledKey()).isEqualTo("first");

        Item expelled = smallK.expelled().poll(1, TimeUnit.SECONDS);
        assertThat(expelled).isNotNull();
        assertThat(expelled.key()).isEqualTo("first");
        assertThat(expelled.count()).isEqualTo(200);
    }

    @Test
    void fadingHalvesBucketAndHeapCountsAndTotal() {
        keeper.add("p", 40);    
        keeper.add("q", 24);
        long beforeTotal = keeper.total();
        keeper.fading();

        assertThat(keeper.total()).isEqualTo(beforeTotal >> 1);
        List<Item> after = keeper.list();
        assertThat(after).extracting(Item::count).containsExactlyInAnyOrder(20, 12);
    }
}
