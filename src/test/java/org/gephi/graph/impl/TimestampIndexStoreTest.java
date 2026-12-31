/*
 * Copyright 2012-2013 Gephi Consortium
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */
package org.gephi.graph.impl;

import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectSet;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.gephi.graph.api.Column;
import org.gephi.graph.api.Graph;
import org.gephi.graph.api.GraphView;
import org.gephi.graph.api.Interval;
import org.gephi.graph.api.Node;
import org.gephi.graph.api.TimeIndex;
import org.gephi.graph.api.types.TimestampDoubleMap;
import org.gephi.graph.api.types.TimestampIntegerMap;
import org.gephi.graph.api.types.TimestampSet;
import org.gephi.graph.api.types.TimestampStringMap;
import org.testng.Assert;
import org.testng.annotations.Test;

public class TimestampIndexStoreTest {

    @Test
    public void testGetIndexFailureReleasesGraphLockAndKeepsNoIndex() {
        GraphStore graphStore = GraphGenerator.generateTinyGraphStore();
        graphStore.getNode("1").addTimestamp(1.0);
        GraphViewImpl view = graphStore.viewStore.createView();
        view.fill();
        TimestampIndexStore<?> store = (TimestampIndexStore<?>) graphStore.timeStore.nodeIndexStore;
        Graph graph = graphStore.viewStore.getGraph(view);
        // The time set of a node holds something that isn't a time set
        graphStore.getNode("2").getAttributes()[GraphStoreConfiguration.ELEMENT_TIMESET_INDEX] = "invalid";

        Assert.assertThrows(ClassCastException.class, () -> store.getIndex(graph));

        Assert.assertEquals(graphStore.lock.getReadHoldCount(), 0);
        Assert.assertTrue(graphStore.lock.writeLock.tryLock());
        graphStore.lock.writeLock.unlock();
        Assert.assertNull(store.viewIndexes.get(view));
    }

    @Test
    public void testEmpty() {
        TimestampIndexStore<Node> store = new TimestampIndexStore<>(Node.class, null, false);
        Assert.assertTrue(store.size() == 0);
    }

    @Test
    public void testAddOne() {
        TimestampIndexStore<Node> store = new TimestampIndexStore<>(Node.class, null, false);
        int a = store.add(1.0);

        Assert.assertEquals(a, 0);
        Assert.assertTrue(store.contains(1.0));
        Assert.assertEquals(store.size(), 1);
        Assert.assertEquals(store.getMap().get(1.0), 0);
    }

    @Test
    public void testAddTwiceSame() {
        TimestampIndexStore<Node> store = new TimestampIndexStore<>(Node.class, null, false);
        int a = store.add(1.0);
        int b = store.add(1.0);

        Assert.assertEquals(a, b);
        Assert.assertTrue(store.contains(1.0));
        Assert.assertEquals(store.size(), 1);
        Assert.assertEquals(store.getMap().get(1.0), 0);
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void testAddInfinityTimestamp() {
        TimestampIndexStore<Node> store = new TimestampIndexStore<>(Node.class, null, false);
        store.add(Double.POSITIVE_INFINITY);
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void testAddNaNTimestamp() {
        TimestampIndexStore<Node> store = new TimestampIndexStore<>(Node.class, null, false);
        store.add(Double.NaN);
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void testContainsNaN() {
        TimestampIndexStore<Node> store = new TimestampIndexStore<>(Node.class, null, false);
        store.contains(Double.NaN);
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void testContainsInfinity() {
        TimestampIndexStore<Node> store = new TimestampIndexStore<>(Node.class, null, false);
        store.contains(Double.POSITIVE_INFINITY);
    }

    @Test
    public void testRemove() {
        TimestampIndexStore<Node> store = new TimestampIndexStore<>(Node.class, null, false);
        store.add(1.0);
        store.remove(1.0);

        Assert.assertTrue(store.size() == 0);
        Assert.assertFalse(store.contains(1.0));
    }

    @Test
    public void testRemoveWithCount() {
        TimestampIndexStore<Node> store = new TimestampIndexStore<>(Node.class, null, false);
        store.add(1.0);
        store.add(1.0);
        store.remove(1.0);

        Assert.assertTrue(store.size() == 1);
        Assert.assertTrue(store.contains(1.0));

        store.remove(1.0);

        Assert.assertTrue(store.size() == 0);
        Assert.assertFalse(store.contains(1.0));
    }

    @Test
    public void testRemoveUnknown() {
        TimestampIndexStore<Node> store = new TimestampIndexStore<>(Node.class, null, false);
        store.remove(1.0);

        Assert.assertTrue(store.size() == 0);
        Assert.assertFalse(store.contains(1.0));
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void testRemoveNaN() {
        TimestampIndexStore<Node> store = new TimestampIndexStore<>(Node.class, null, false);
        store.remove(Double.NaN);
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void testRemoveInfinity() {
        TimestampIndexStore<Node> store = new TimestampIndexStore<>(Node.class, null, false);
        store.remove(Double.POSITIVE_INFINITY);
    }

    @Test
    public void testNotContains() {
        TimestampIndexStore<Node> store = new TimestampIndexStore<>(Node.class, null, false);
        Assert.assertFalse(store.contains(1.0));
    }

    @Test
    public void testAddAfterRemove() {
        TimestampIndexStore<Node> store = new TimestampIndexStore<>(Node.class, null, false);
        store.add(1.0);
        store.remove(1.0);
        int a = store.add(2.0);

        Assert.assertEquals(a, 0);
        Assert.assertTrue(store.contains(2.0));
    }

    @Test
    public void testContains() {
        TimestampIndexStore<Node> store = new TimestampIndexStore<>(Node.class, null, false);

        Assert.assertFalse(store.contains(1.0));

        store.add(1.0);

        Assert.assertTrue(store.contains(1.0));

        store.remove(1.0);

        Assert.assertFalse(store.contains(1.0));
    }

    @Test
    public void testGarbage() {
        TimestampIndexStore<Node> store = new TimestampIndexStore<>(Node.class, null, false);

        store.add(1.0);
        int pos = store.add(2.0);
        store.add(3.0);
        store.remove(2.0);

        Assert.assertEquals(1, store.garbageQueue.size());
        Assert.assertEquals(pos, store.garbageQueue.firstInt());
        Assert.assertEquals(2, store.size());

        int pos2 = store.add(6.0);

        Assert.assertEquals(pos, pos2);
        Assert.assertTrue(store.garbageQueue.isEmpty());
        Assert.assertEquals(3, store.size());
    }

    @Test
    public void testClear() {
        TimestampIndexStore<Node> store = new TimestampIndexStore<>(Node.class, null, false);
        store.clear();

        store.add(1.0);

        store.clear();

        Assert.assertEquals(0, store.size());
    }

    @Test
    public void testDeepEqualsEmpty() {
        TimestampIndexStore<Node> store1 = new TimestampIndexStore<>(Node.class, null, false);
        Assert.assertFalse(store1.deepEquals(null));
        Assert.assertTrue(store1.deepEquals(store1));

        TimestampIndexStore<Node> store2 = new TimestampIndexStore<>(Node.class, null, false);
        Assert.assertTrue(store1.deepEquals(store2));
    }

    @Test
    public void testDeepHashCodeEmpty() {
        TimestampIndexStore<Node> store1 = new TimestampIndexStore<>(Node.class, null, false);
        Assert.assertEquals(store1.deepHashCode(), store1.deepHashCode());

        TimestampIndexStore<Node> store2 = new TimestampIndexStore<>(Node.class, null, false);
        Assert.assertEquals(store1.deepHashCode(), store2.deepHashCode());
    }

    @Test
    public void testDeepEquals() {
        TimestampIndexStore<Node> store1 = new TimestampIndexStore<>(Node.class, null, false);
        store1.add(1.0);
        store1.add(2.0);
        store1.add(3.0);
        store1.remove(1.0);

        TimestampIndexStore<Node> store2 = new TimestampIndexStore<>(Node.class, null, false);
        store2.add(1.0);
        store2.add(2.0);
        store2.add(3.0);
        store2.remove(1.0);

        TimestampIndexStore<Node> store3 = new TimestampIndexStore<>(Node.class, null, false);
        store3.add(1.0);

        TimestampIndexStore<Node> store4 = new TimestampIndexStore<>(Node.class, null, false);
        store4.add(1.0);
        store4.add(1.0);

        Assert.assertTrue(store1.deepEquals(store2));
        Assert.assertFalse(store1.deepEquals(store3));
        Assert.assertFalse(store3.deepEquals(store4));
    }

    @Test
    public void testDeepHashCode() {
        TimestampIndexStore<Node> store1 = new TimestampIndexStore<>(Node.class, null, false);
        store1.add(1.0);
        store1.add(2.0);
        store1.add(3.0);
        store1.remove(1.0);

        TimestampIndexStore<Node> store2 = new TimestampIndexStore<>(Node.class, null, false);
        store2.add(1.0);
        store2.add(2.0);
        store2.add(3.0);
        store2.remove(1.0);

        TimestampIndexStore<Node> store3 = new TimestampIndexStore<>(Node.class, null, false);
        store3.add(1.0);

        TimestampIndexStore<Node> store4 = new TimestampIndexStore<>(Node.class, null, false);
        store4.add(1.0);
        store4.add(1.0);

        Assert.assertEquals(store1.deepHashCode(), store2.deepHashCode());
        Assert.assertNotEquals(store1.deepHashCode(), store3.deepHashCode());
        Assert.assertNotEquals(store3.deepHashCode(), store4.deepHashCode());
    }

    @Test
    public void testReplaceTimeMap() {
        TimestampIndexStore<Node> store = new TimestampIndexStore<>(Node.class, null, false);
        TimestampDoubleMap oldMap = new TimestampDoubleMap();
        oldMap.put(1.0, 1.0);
        oldMap.put(2.0, 1.0);
        TimestampDoubleMap newMap = new TimestampDoubleMap();
        newMap.put(2.0, 2.0);
        newMap.put(3.0, 2.0);
        store.add(oldMap);
        store.add(2.0);

        store.replace(oldMap, newMap);

        Assert.assertEquals(store.size(), 2);
        Assert.assertFalse(store.contains(1.0));
        Assert.assertEquals(store.countMap[(Integer) store.timeSortedMap.get(2.0)], 2);
        Assert.assertEquals(store.countMap[(Integer) store.timeSortedMap.get(3.0)], 1);
    }

    @Test
    public void testReplaceTimeSet() {
        TimestampIndexStore<Node> store = new TimestampIndexStore<>(Node.class, null, true);
        NodeImpl nodeImpl = new NodeImpl(0);
        TimestampSet oldSet = new TimestampSet();
        oldSet.add(1.0);
        oldSet.add(2.0);
        TimestampSet newSet = new TimestampSet();
        newSet.add(2.0);
        newSet.add(3.0);
        store.add(oldSet, nodeImpl);

        store.replace(oldSet, newSet, nodeImpl);

        Assert.assertEquals(store.size(), 2);
        Assert.assertEquals(getArrayFromIterable(store.mainIndex.get(1.0)).length, 0);
        Assert.assertEquals(getArrayFromIterable(store.mainIndex.get(2.0))[0], nodeImpl);
        Assert.assertEquals(getArrayFromIterable(store.mainIndex.get(3.0))[0], nodeImpl);
        Assert.assertEquals(store.countMap[(Integer) store.timeSortedMap.get(2.0)], 1);
    }

    @Test
    public void testAddElement() {
        TimestampIndexStore<Node> store = new TimestampIndexStore<>(Node.class, null, true);

        NodeImpl nodeImpl = new NodeImpl(0);

        store.add(1.0, nodeImpl);

        Assert.assertEquals(getArrayFromIterable(store.mainIndex.get(1.0))[0], nodeImpl);
    }

    @Test
    public void testRemoveElement() {
        TimestampIndexStore<Node> store = new TimestampIndexStore<>(Node.class, null, true);

        NodeImpl nodeImpl = new NodeImpl(0);

        store.add(1.0, nodeImpl);
        store.remove(1.0, nodeImpl);

        Assert.assertEquals(getArrayFromIterable(store.mainIndex.get(1.0)).length, 0);
    }

    @Test
    public void testIndexNode() {
        GraphStore graphStore = new GraphStore();
        TimeStore timestampStore = graphStore.timeStore;
        TimestampIndexStore store = (TimestampIndexStore) timestampStore.nodeIndexStore;

        NodeImpl nodeImpl = (NodeImpl) graphStore.factory.newNode("0");
        nodeImpl.addTimestamp(1.0);
        nodeImpl.addTimestamp(2.0);

        store.index(nodeImpl);
        Assert.assertEquals(store.size(), 2);

        ObjectSet r = new ObjectOpenHashSet(getArrayFromIterable(store.mainIndex.get(new Interval(1.0, 2.0))));
        Assert.assertTrue(r.contains(nodeImpl));
        Assert.assertEquals(r.size(), 1);
    }

    @Test
    public void testIndexNodeAdd() {
        GraphStore graphStore = new GraphStore();
        TimeStore timestampStore = graphStore.timeStore;
        TimestampIndexStore store = (TimestampIndexStore) timestampStore.nodeIndexStore;

        NodeImpl nodeImpl = (NodeImpl) graphStore.factory.newNode("0");
        nodeImpl.addTimestamp(1.0);
        nodeImpl.addTimestamp(2.0);

        graphStore.addNode(nodeImpl);
        Assert.assertEquals(store.size(), 2);

        ObjectSet r = new ObjectOpenHashSet(getArrayFromIterable(store.mainIndex.get(new Interval(1.0, 2.0))));
        Assert.assertTrue(r.contains(nodeImpl));
        Assert.assertEquals(r.size(), 1);
    }

    @Test
    public void testClearNode() {
        GraphStore graphStore = new GraphStore();
        TimeStore timestampStore = graphStore.timeStore;
        TimestampIndexStore store = (TimestampIndexStore) timestampStore.nodeIndexStore;

        NodeImpl nodeImpl = (NodeImpl) graphStore.factory.newNode("0");
        nodeImpl.addTimestamp(1.0);
        nodeImpl.addTimestamp(2.0);

        store.index(nodeImpl);
        store.clear(nodeImpl);

        Assert.assertEquals(store.size(), 0);

        ObjectSet r = new ObjectOpenHashSet(getArrayFromIterable(store.mainIndex.get(new Interval(1.0, 2.0))));
        Assert.assertFalse(r.contains(nodeImpl));
        Assert.assertEquals(r.size(), 0);
    }

    @Test
    public void testClearNodeWithAttributes() {
        GraphStore graphStore = new GraphStore();
        TimeStore timestampStore = graphStore.timeStore;
        TimestampIndexStore store = (TimestampIndexStore) timestampStore.nodeIndexStore;

        Column col = graphStore.nodeTable.addColumn("foo", TimestampStringMap.class);
        NodeImpl nodeImpl = (NodeImpl) graphStore.factory.newNode("0");
        nodeImpl.setAttribute(col, "bar", 1.0);

        store.index(nodeImpl);
        store.clear(nodeImpl);

        Assert.assertEquals(store.size(), 0);
    }

    @Test
    public void testClearRemove() {
        GraphStore graphStore = new GraphStore();
        TimeStore timestampStore = graphStore.timeStore;
        TimestampIndexStore store = (TimestampIndexStore) timestampStore.nodeIndexStore;

        NodeImpl nodeImpl = (NodeImpl) graphStore.factory.newNode("0");
        nodeImpl.addTimestamp(1.0);
        nodeImpl.addTimestamp(2.0);

        graphStore.addNode(nodeImpl);
        graphStore.removeNode(nodeImpl);

        Assert.assertEquals(store.size(), 0);

        ObjectSet r = new ObjectOpenHashSet(getArrayFromIterable(store.mainIndex.get(new Interval(1.0, 2.0))));
        Assert.assertFalse(r.contains(nodeImpl));
        Assert.assertEquals(r.size(), 0);
    }

    @Test
    public void testAddAfterAdd() {
        GraphStore graphStore = new GraphStore();
        TimeStore timestampStore = graphStore.timeStore;
        TimestampIndexStore store = (TimestampIndexStore) timestampStore.nodeIndexStore;

        NodeImpl nodeImpl = (NodeImpl) graphStore.factory.newNode("0");
        nodeImpl.addTimestamp(1.0);
        nodeImpl.addTimestamp(2.0);

        graphStore.addNode(nodeImpl);
        nodeImpl.addTimestamp(3.0);

        Assert.assertEquals(store.size(), 3);

        ObjectSet r = new ObjectOpenHashSet(getArrayFromIterable(store.mainIndex.get(new Interval(3.0, 3.0))));
        Assert.assertTrue(r.contains(nodeImpl));
        Assert.assertEquals(r.size(), 1);
    }

    @Test
    public void testRemoveAfterAdd() {
        GraphStore graphStore = new GraphStore();
        TimeStore timestampStore = graphStore.timeStore;
        TimestampIndexStore store = (TimestampIndexStore) timestampStore.nodeIndexStore;

        NodeImpl nodeImpl = (NodeImpl) graphStore.factory.newNode("0");
        nodeImpl.addTimestamp(1.0);
        nodeImpl.addTimestamp(2.0);

        graphStore.addNode(nodeImpl);
        nodeImpl.removeTimestamp(1.0);

        Assert.assertEquals(store.size(), 1);

        ObjectSet r = new ObjectOpenHashSet(getArrayFromIterable(store.mainIndex.get(new Interval(1.0, 1.0))));
        Assert.assertFalse(r.contains(nodeImpl));
        Assert.assertEquals(r.size(), 0);

        ObjectSet r2 = new ObjectOpenHashSet(getArrayFromIterable(store.mainIndex.get(new Interval(2.0, 2.0))));
        Assert.assertTrue(r2.contains(nodeImpl));
        Assert.assertEquals(r2.size(), 1);
    }

    @Test
    public void testSetAttribute() {
        GraphStore graphStore = new GraphStore();
        TimeStore timestampStore = graphStore.timeStore;
        TimestampIndexStore store = (TimestampIndexStore) timestampStore.nodeIndexStore;

        Column col = graphStore.nodeTable.addColumn("col", TimestampStringMap.class);
        NodeImpl nodeImpl = (NodeImpl) graphStore.factory.newNode("0");
        graphStore.addNode(nodeImpl);

        TimestampStringMap s1 = new TimestampStringMap();
        s1.put(1.0, "foo");
        s1.put(2.0, "bar");

        nodeImpl.setAttribute(col, s1);

        Assert.assertEquals(store.size(), 2);
        Assert.assertTrue(store.contains(1.0));
        Assert.assertTrue(store.contains(2.0));

        nodeImpl.setAttribute(col, new TimestampStringMap());
        Assert.assertEquals(store.size(), 0);
        Assert.assertFalse(store.contains(1.0));
        Assert.assertFalse(store.contains(2.0));
    }

    @Test
    public void testSetAttributeTimestampCounts() {
        GraphStore graphStore = new GraphStore();
        TimestampIndexStore store = (TimestampIndexStore) graphStore.timeStore.nodeIndexStore;

        Column col = graphStore.nodeTable.addColumn("col", TimestampStringMap.class);
        NodeImpl nodeImpl = (NodeImpl) graphStore.factory.newNode("0");
        graphStore.addNode(nodeImpl);

        nodeImpl.setAttribute(col, "foo", 1.0);
        nodeImpl.setAttribute(col, "bar", 2.0);
        nodeImpl.setAttribute(col, "baz", 3.0);
        // Overwriting an existing timestamp is not a new reference
        nodeImpl.setAttribute(col, "qux", 1.0);

        Assert.assertEquals(store.size(), 3);
        Assert.assertEquals(store.countMap[(Integer) store.timeSortedMap.get(1.0)], 1);
        Assert.assertEquals(store.countMap[(Integer) store.timeSortedMap.get(2.0)], 1);
        Assert.assertEquals(store.countMap[(Integer) store.timeSortedMap.get(3.0)], 1);

        // One reference each, so each removal frees its timestamp
        nodeImpl.removeAttribute(col, 1.0);
        Assert.assertFalse(store.contains(1.0));
        nodeImpl.removeAttribute(col);
        Assert.assertEquals(store.size(), 0);
        Assert.assertFalse(store.contains(2.0));
        Assert.assertFalse(store.contains(3.0));
    }

    @Test
    public void testSetAttributeTimestampSharedWithTimeSet() {
        GraphStore graphStore = new GraphStore();
        TimestampIndexStore store = (TimestampIndexStore) graphStore.timeStore.nodeIndexStore;

        Column col = graphStore.nodeTable.addColumn("col", TimestampStringMap.class);
        NodeImpl nodeImpl = (NodeImpl) graphStore.factory.newNode("0");
        graphStore.addNode(nodeImpl);

        nodeImpl.addTimestamp(1.0);
        nodeImpl.setAttribute(col, "foo", 1.0);
        Assert.assertEquals(store.countMap[(Integer) store.timeSortedMap.get(1.0)], 2);

        nodeImpl.removeAttribute(col, 1.0);
        Assert.assertTrue(store.contains(1.0));
        nodeImpl.removeTimestamp(1.0);
        Assert.assertFalse(store.contains(1.0));
    }

    @Test
    public void testRemoveAttributeTimestamp() {
        GraphStore graphStore = new GraphStore();
        TimeStore timestampStore = graphStore.timeStore;
        TimestampIndexStore store = (TimestampIndexStore) timestampStore.nodeIndexStore;

        NodeImpl nodeImpl = (NodeImpl) graphStore.factory.newNode("0");
        graphStore.addNode(nodeImpl);
        nodeImpl.addTimestamp(3.0);
        Assert.assertTrue(store.contains(3.0));

        nodeImpl.removeAttribute(graphStore.nodeTable.getColumn(GraphStoreConfiguration.ELEMENT_TIMESET_INDEX));
        Assert.assertEquals(store.size(), 0);
        Assert.assertFalse(store.contains(3.0));
    }

    @Test
    public void testAddWithAttribute() {
        GraphStore graphStore = new GraphModelImpl().store;
        TimeStore timestampStore = graphStore.timeStore;
        TimestampIndexStore store = (TimestampIndexStore) timestampStore.nodeIndexStore;

        NodeImpl nodeImpl = (NodeImpl) graphStore.factory.newNode("0");
        graphStore.addNode(nodeImpl);
        nodeImpl.addTimestamp(3.0);

        Column col = graphStore.nodeTable.addColumn("0", TimestampIntegerMap.class);
        nodeImpl.setAttribute(col, 42, 4.0);
        Assert.assertTrue(store.contains(4.0));

        Object[] nodes = getArrayFromIterable(store.getIndex(graphStore).get(new Interval(3.0, 4.0)));
        Assert.assertEquals(nodes.length, 1);
        Assert.assertSame(nodes[0], nodeImpl);
        Assert.assertTrue(store.getIndex(graphStore).get(4.0).toCollection().isEmpty());
    }

    @Test
    public void testCreateView() {
        GraphStore graphStore = GraphGenerator.generateTinyGraphStore();
        NodeImpl n1 = graphStore.getNode("1");
        n1.addTimestamp(1.0);
        n1.addTimestamp(2.0);

        TimeStore timestampStore = graphStore.timeStore;
        TimestampIndexStore store = (TimestampIndexStore) timestampStore.nodeIndexStore;

        GraphView view = graphStore.viewStore.createView();
        Graph graph = graphStore.viewStore.getGraph(view);
        TimeIndexImpl index = store.createViewIndex(graph);
        Assert.assertSame(store.getIndex(graph), index);
        Assert.assertFalse(index.hasElements());
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void testCreateViewMainView() {
        GraphStore graphStore = new GraphStore();
        TimeStore timestampStore = graphStore.timeStore;
        TimestampIndexStore store = (TimestampIndexStore) timestampStore.nodeIndexStore;
        store.createViewIndex(graphStore);
    }

    @Test(expectedExceptions = IllegalArgumentException.class)
    public void testDeleteViewMainView() {
        GraphStore graphStore = new GraphStore();
        TimeStore timestampStore = graphStore.timeStore;
        TimestampIndexStore store = (TimestampIndexStore) timestampStore.nodeIndexStore;
        store.deleteViewIndex(graphStore);
    }

    @Test
    public void testCreateViewWithElements() {
        GraphStore graphStore = GraphGenerator.generateTinyGraphStore();
        NodeImpl n1 = graphStore.getNode("1");
        n1.addTimestamp(1.0);
        n1.addTimestamp(2.0);

        TimeStore timestampStore = graphStore.timeStore;
        TimestampIndexStore store = (TimestampIndexStore) timestampStore.nodeIndexStore;

        GraphViewImpl view = graphStore.viewStore.createView();
        Graph graph = graphStore.viewStore.getGraph(view);
        view.fill();
        TimeIndexImpl index = store.createViewIndex(graph);
        Assert.assertTrue(index.hasElements());
    }

    @Test
    public void testDeleteViewWithElements() {
        GraphStore graphStore = GraphGenerator.generateTinyGraphStore();
        NodeImpl n1 = graphStore.getNode("1");
        n1.addTimestamp(1.0);
        n1.addTimestamp(2.0);

        TimeStore timestampStore = graphStore.timeStore;
        TimestampIndexStore store = (TimestampIndexStore) timestampStore.nodeIndexStore;

        GraphViewImpl view = graphStore.viewStore.createView();
        Graph graph = graphStore.viewStore.getGraph(view);
        view.fill();
        TimeIndexImpl index = store.createViewIndex(graph);
        store.deleteViewIndex(graph);
        Assert.assertFalse(index.hasElements());
        Assert.assertFalse(store.viewIndexes.containsKey(view));
    }

    @Test
    public void testIndexWithView() {
        GraphStore graphStore = GraphGenerator.generateTinyGraphStore();
        NodeImpl n1 = graphStore.getNode("1");
        n1.addTimestamp(1.0);

        TimeStore timestampStore = graphStore.timeStore;
        TimestampIndexStore store = (TimestampIndexStore) timestampStore.nodeIndexStore;

        GraphViewImpl view = graphStore.viewStore.createView();
        Graph graph = graphStore.viewStore.getGraph(view);

        TimeIndexImpl index = store.createViewIndex(graph);
        graph.addNode(n1);

        Assert.assertTrue(index.hasElements());
        Assert.assertSame(getArrayFromIterable(index.get(1.0))[0], n1);
    }

    @Test
    public void testClearWithView() {
        GraphStore graphStore = GraphGenerator.generateTinyGraphStore();
        NodeImpl n1 = graphStore.getNode("1");
        n1.addTimestamp(1.0);

        TimeStore timestampStore = graphStore.timeStore;
        TimestampIndexStore store = (TimestampIndexStore) timestampStore.nodeIndexStore;

        GraphViewImpl view = graphStore.viewStore.createView();
        Graph graph = graphStore.viewStore.getGraph(view);
        view.fill();
        TimeIndexImpl index = store.createViewIndex(graph);
        store.clear();
        Assert.assertFalse(index.hasElements());
    }

    @Test
    public void testRemoveWithView() {
        GraphStore graphStore = GraphGenerator.generateTinyGraphStore();
        NodeImpl n1 = graphStore.getNode("1");
        n1.addTimestamp(1.0);

        TimeStore timestampStore = graphStore.timeStore;
        TimestampIndexStore store = (TimestampIndexStore) timestampStore.nodeIndexStore;

        GraphViewImpl view = graphStore.viewStore.createView();
        Graph graph = graphStore.viewStore.getGraph(view);
        view.fill();
        TimeIndexImpl index = store.createViewIndex(graph);
        n1.removeTimestamp(1.0);
        Assert.assertFalse(index.hasElements());
    }

    @Test
    public void testClearElementWithView() {
        GraphStore graphStore = GraphGenerator.generateTinyGraphStore();
        NodeImpl n1 = graphStore.getNode("1");
        n1.addTimestamp(1.0);

        TimeStore timestampStore = graphStore.timeStore;
        TimestampIndexStore store = (TimestampIndexStore) timestampStore.nodeIndexStore;

        GraphViewImpl view = graphStore.viewStore.createView();
        Graph graph = graphStore.viewStore.getGraph(view);
        view.fill();
        TimeIndexImpl index = store.createViewIndex(graph);
        n1.destroyAttributes();
        Assert.assertFalse(index.hasElements());
    }

    @Test
    public void testClearViewWithView() {
        GraphStore graphStore = GraphGenerator.generateTinyGraphStore();
        NodeImpl n1 = graphStore.getNode("1");
        n1.addTimestamp(1.0);

        TimeStore timestampStore = graphStore.timeStore;
        TimestampIndexStore store = (TimestampIndexStore) timestampStore.nodeIndexStore;

        GraphViewImpl view = graphStore.viewStore.createView();
        Graph graph = graphStore.viewStore.getGraph(view);
        view.fill();
        TimeIndexImpl index = store.createViewIndex(graph);
        view.clear();
        Assert.assertFalse(index.hasElements());
    }

    @Test
    public void testGetIndexViewNotIndexed() {
        GraphStore graphStore = GraphGenerator.generateTinyGraphStore();
        TimestampIndexStore<Node> store = new TimestampIndexStore<>(Node.class, null, false);
        GraphView view = graphStore.viewStore.createView();
        Graph graph = graphStore.viewStore.getGraph(view);
        Assert.assertNull(store.getIndex(graph));
    }

    @Test
    public void testGetIndexWithViewTakesGraphLockBeforeTableLock() throws Exception {
        GraphStore graphStore = GraphGenerator.generateTinyGraphStore();
        TimestampIndexStore<Node> store = (TimestampIndexStore<Node>) graphStore.timeStore.nodeIndexStore;
        Graph graph = graphStore.viewStore.getGraph(graphStore.viewStore.createView());

        assertWaitsForGraphLockWithoutTableLock(graphStore, store.lock, () -> store.getIndex(graph));
        Assert.assertNotNull(store.viewIndexes.get(graph.getView()));
    }

    @Test
    public void testGetExistingViewIndexWithoutGraphLock() throws Exception {
        GraphStore graphStore = GraphGenerator.generateTinyGraphStore();
        TimestampIndexStore<Node> store = (TimestampIndexStore<Node>) graphStore.timeStore.nodeIndexStore;
        Graph graph = graphStore.viewStore.getGraph(graphStore.viewStore.createView());
        TimeIndex index = store.getIndex(graph);

        ExecutorService executor = Executors.newSingleThreadExecutor();
        graphStore.writeLock();
        try {
            Assert.assertSame(executor.submit(() -> store.getIndex(graph)).get(10, TimeUnit.SECONDS), index);
        } finally {
            graphStore.writeUnlock();
            executor.shutdownNow();
        }
    }

    @Test
    public void testRemoveTimestampWithViewIndexWithoutGraphLock() throws Exception {
        GraphStore graphStore = GraphGenerator.generateTinyGraphStore();
        NodeImpl n1 = graphStore.getNode("1");
        NodeImpl n2 = graphStore.getNode("2");
        n1.addTimestamp(1.0);
        n2.addTimestamp(1.0);
        n2.addTimestamp(2.0);

        GraphViewImpl view = graphStore.viewStore.createView();
        view.addNode(n1);
        view.addNode(n2);
        TimestampIndexStore<Node> store = (TimestampIndexStore<Node>) graphStore.timeStore.nodeIndexStore;
        TimeIndex<Node> index = store.getIndex(graphStore.viewStore.getGraph(view));

        ExecutorService executor = Executors.newSingleThreadExecutor();
        graphStore.writeLock();
        try {
            // n2 keeps 1.0 so the timestamp stays in the store and the view index is what's checked
            executor.submit(() -> {
                n1.removeTimestamp(1.0);
                n2.removeTimestamp(2.0);
            }).get(10, TimeUnit.SECONDS);
        } finally {
            graphStore.writeUnlock();
            executor.shutdownNow();
        }
        Assert.assertEquals(getArrayFromIterable(index.get(1.0)), new Node[] { n2 });
        Assert.assertEquals(getArrayFromIterable(index.get(2.0)).length, 0);
    }

    @Test
    public void testClearInViewElementNotInView() {
        GraphStore graphStore = GraphGenerator.generateTinyGraphStore();
        NodeImpl n1 = graphStore.getNode("1");
        n1.addTimestamp(1.0);

        TimestampIndexStore store = (TimestampIndexStore) graphStore.timeStore.nodeIndexStore;

        GraphViewImpl view = graphStore.viewStore.createView();
        Graph graph = graphStore.viewStore.getGraph(view);
        store.createViewIndex(graph);

        // n1 has timestamp 1.0 in timeSortedMap but was never added to the (empty) view
        // index
        // clearInView previously threw ArrayIndexOutOfBoundsException
        store.clearInView(n1, view);
    }

    @Test(timeOut = 30000)
    public void testTimeSettersDuringNodeAddAndRemove() throws Exception {
        GraphModelImpl graphModel = new GraphModelImpl();
        GraphStore graphStore = graphModel.store;
        Column column = graphModel.getNodeTable().addColumn("weight", TimestampDoubleMap.class);
        Node node = graphStore.factory.newNode("1");
        graphStore.addNode(node);
        GraphView view = graphModel.createView();
        Graph viewGraph = graphModel.getGraph(view);
        // Creates the view's time index
        graphModel.getTimeBounds(view);

        // Changing a node's times while another thread adds and removes it makes neither throw
        AtomicBoolean done = new AtomicBoolean();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> times = executor.submit(() -> {
                while (!done.get()) {
                    node.addTimestamp(1.0);
                    node.addTimestamp(2.0);
                    node.setAttribute(column, 1.0, 1.0);
                    node.setAttribute(column, 2.0, 3.0);
                    node.removeAttribute(column, 1.0);
                    node.removeAttribute(column, 3.0);
                    node.removeTimestamp(1.0);
                    node.removeTimestamp(2.0);
                }
            });
            try {
                for (int i = 0; i < 20000; i++) {
                    graphStore.removeNode(node);
                    graphStore.addNode(node);
                    viewGraph.addNode(node);
                    viewGraph.removeNode(node);
                }
            } finally {
                done.set(true);
            }
            times.get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
        Assert.assertEquals(graphStore.getNodes().toArray(), new Node[] { node });
    }

    // UTILITY
    private <T> Object[] getArrayFromIterable(Iterable<T> iterable) {
        List<T> list = new ArrayList<>();
        for (T t : iterable) {
            list.add(t);
        }
        return list.toArray();
    }

    private static void assertWaitsForGraphLockWithoutTableLock(GraphStore graphStore, TableLockImpl tableLock, Runnable operation) throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> future;
            graphStore.writeLock();
            try {
                future = executor.submit(operation);
                while (!graphStore.lock.readWriteLock.hasQueuedThreads() && !future.isDone()) {
                    Thread.sleep(1);
                }
                Assert.assertFalse(future.isDone());
                Assert.assertFalse(tableLock.lock.isLocked());
            } finally {
                graphStore.writeUnlock();
            }
            future.get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
    }
}
