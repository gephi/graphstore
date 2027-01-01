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

import it.unimi.dsi.fastutil.ints.IntRBTreeSet;
import it.unimi.dsi.fastutil.ints.IntSortedSet;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Map.Entry;
import org.gephi.graph.api.Edge;
import org.gephi.graph.api.Element;
import org.gephi.graph.api.ElementIterable;
import org.gephi.graph.api.Graph;
import org.gephi.graph.api.GraphView;
import org.gephi.graph.api.Node;
import org.gephi.graph.api.TimeIndex;
import org.gephi.graph.api.types.TimeMap;
import org.gephi.graph.api.types.TimeSet;
import org.gephi.graph.impl.utils.MapDeepEquals;

public abstract class TimeIndexStore<T extends Element, K, S extends TimeSet<K>, M extends TimeMap<K, ?>> {

    // Lock
    protected final TableLockImpl lock;
    // Called after the number of time keys changed, while the lock is held (optional)
    private final Runnable sizeListener;
    // Element
    protected final Class<T> elementType;
    // Timestamp index management
    protected final Map<K, Integer> timeSortedMap;
    protected final IntSortedSet garbageQueue;
    protected int[] countMap;
    protected int length;
    // Index
    protected TimeIndexImpl mainIndex;
    protected final Map<GraphView, TimeIndexImpl> viewIndexes;

    protected TimeIndexStore(Class<T> type, TableLockImpl lock, boolean indexed, Map<K, Integer> sortedMap, Runnable sizeListener) {
        this.elementType = type;
        this.lock = lock;
        this.sizeListener = sizeListener;

        garbageQueue = new IntRBTreeSet();
        // Subclass
        timeSortedMap = sortedMap;
        countMap = new int[0];

        viewIndexes = indexed ? new Object2ObjectOpenHashMap<>() : null;
    }

    private void sizeChanged() {
        if (sizeListener != null) {
            sizeListener.run();
        }
    }

    protected abstract void checkK(K k);

    protected abstract double getLow(K k);

    protected abstract TimeIndexImpl createIndex(boolean main);

    protected Integer add(K k) {
        checkK(k);

        lock();
        try {
            Integer id = timeSortedMap.get(k);
            if (id == null) {
                if (!garbageQueue.isEmpty()) {
                    id = garbageQueue.firstInt();
                    garbageQueue.remove(id);
                } else {
                    id = length++;
                }
                timeSortedMap.put(k, id);
                ensureArraySize(id);
                countMap[id] = 1;
                sizeChanged();
            } else {
                countMap[id]++;
            }

            return id;
        } finally {
            unlock();
        }
    }

    public void add(K k, Element element) {
        lock();
        try {
            int timeIndex = add(k);

            if (mainIndex != null) {
                mainIndex.add(timeIndex, element);

                if (!viewIndexes.isEmpty()) {
                    for (Entry<GraphView, TimeIndexImpl> entry : viewIndexes.entrySet()) {
                        GraphViewImpl graphView = (GraphViewImpl) entry.getKey();
                        boolean node = element instanceof Node;
                        if (node ? graphView.containsNode((Node) element) : graphView.containsEdge((Edge) element)) {
                            entry.getValue().add(timeIndex, element);
                        }
                    }

                }
            }
        } finally {
            unlock();
        }
    }

    public void add(TimeMap<K, ?> timeMap) {
        for (K timeKey : timeMap.toKeysArray()) {
            add(timeKey);
        }
    }

    public void add(TimeSet<K> timeSet, Element element) {
        for (K timeKey : timeSet.toArray()) {
            add(timeKey, element);
        }
    }

    protected Integer remove(K k) {
        lock();
        try {
            checkK(k);

            Integer id = timeSortedMap.get(k);
            if (id != null) {
                if (--countMap[id] == 0) {
                    garbageQueue.add(id);
                    timeSortedMap.remove(k);
                    sizeChanged();
                }
            }
            return id;
        } finally {
            unlock();
        }
    }

    public void remove(K k, Element element) {
        lock();
        try {
            Integer timeIndex = remove(k);
            if (timeIndex == null) {
                return;
            }

            if (mainIndex != null) {
                mainIndex.remove(timeIndex, element);

                if (!viewIndexes.isEmpty()) {
                    for (Entry<GraphView, TimeIndexImpl> entry : viewIndexes.entrySet()) {
                        // Reads the view directly, the graph lock can't be taken while holding the table lock
                        GraphViewImpl graphView = (GraphViewImpl) entry.getKey();
                        boolean node = element instanceof Node;
                        if (node ? graphView.containsNode((Node) element) : graphView.containsEdge((Edge) element)) {
                            entry.getValue().remove(timeIndex, element);
                        }
                    }
                }
            }

        } finally {
            unlock();
        }
    }

    public void remove(M timeMap) {
        for (K timeKey : timeMap.toKeysArray()) {
            remove(timeKey);
        }
    }

    public void remove(S timeSet, Element element) {
        for (K timeKey : timeSet.toArray()) {
            remove(timeKey, element);
        }
    }

    // Adds the times only the new value holds, then removes the times only the old value held, so a time in both stays
    // in the index
    public void replace(TimeMap<K, ?> oldTimeMap, TimeMap<K, ?> newTimeMap) {
        lock();
        try {
            for (K timeKey : newTimeMap.toKeysArray()) {
                if (!oldTimeMap.contains(timeKey)) {
                    add(timeKey);
                }
            }
            for (K timeKey : oldTimeMap.toKeysArray()) {
                if (!newTimeMap.contains(timeKey)) {
                    remove(timeKey);
                }
            }
        } finally {
            unlock();
        }
    }

    public void replace(TimeSet<K> oldTimeSet, TimeSet<K> newTimeSet, Element element) {
        lock();
        try {
            for (K timeKey : newTimeSet.toArray()) {
                if (!oldTimeSet.contains(timeKey)) {
                    add(timeKey, element);
                }
            }
            for (K timeKey : oldTimeSet.toArray()) {
                if (!newTimeSet.contains(timeKey)) {
                    remove(timeKey, element);
                }
            }
        } finally {
            unlock();
        }
    }

    public boolean contains(K k) {
        checkK(k);

        lock();
        try {
            return timeSortedMap.containsKey(k);
        } finally {
            unlock();
        }
    }

    public void index(Element element) {
        synchronized (element) {
            S timeSet = getTimeSet(element);
            lock();
            try {
                if (timeSet != null) {
                    add(timeSet, element);
                }
                for (Object val : ((ElementImpl) element).attributes.getBackingArray()) {
                    if (val instanceof TimeMap) {
                        TimeMap dynamicValue = (TimeMap) val;
                        add(dynamicValue);
                    }
                }
            } finally {
                unlock();
            }
        }
    }

    public void clear(Element element) {
        synchronized (element) {
            S timeSet = getTimeSet(element);
            lock();
            try {
                if (timeSet != null) {
                    remove(timeSet, element);
                }
                for (Object val : ((ElementImpl) element).attributes.getBackingArray()) {
                    if (val instanceof TimeMap) {
                        TimeMap dynamicValue = (TimeMap) val;
                        remove((M) dynamicValue);
                    }
                }
            } finally {
                unlock();
            }
        }
    }

    public void clear() {
        lock();
        try {
            timeSortedMap.clear();
            garbageQueue.clear();
            countMap = new int[0];
            length = 0;
            sizeChanged();

            if (mainIndex != null) {
                mainIndex.clear();

                if (!viewIndexes.isEmpty()) {
                    for (TimeIndexImpl index : viewIndexes.values()) {
                        index.clear();
                    }
                }
            }
        } finally {
            unlock();
        }
    }

    public int size() {
        return timeSortedMap.size();
    }

    public TimeIndex getIndex(Graph graph) {
        GraphView view = graph.getView();
        if (view.isMainView()) {
            return mainIndex;
        }
        if (viewIndexes == null) {
            return null;
        }
        lock();
        try {
            TimeIndexImpl viewIndex = viewIndexes.get(view);
            if (viewIndex != null) {
                return viewIndex;
            }
        } finally {
            unlock();
        }
        // The graph lock is taken first, as indexing the view requires it
        graph.readLock();
        lock();
        try {
            if (((GraphViewImpl) view).isDestroyed()) {
                throw new IllegalArgumentException("The view doesn't exist");
            }
            TimeIndexImpl viewIndex = viewIndexes.get(view);
            if (viewIndex == null) {
                // TODO Make the auto-creation optional?
                viewIndex = createViewIndex(graph);
            }
            return viewIndex;
        } finally {
            unlock();
            graph.readUnlock();
        }
    }

    protected TimeIndexImpl createViewIndex(Graph graph) {
        if (graph.getView().isMainView()) {
            throw new IllegalArgumentException("Can't create a view index for the main view");
        }

        TimeIndexImpl viewIndex = createIndex(false);
        // TODO: Check view doesn't exist already
        viewIndexes.put(graph.getView(), viewIndex);

        try {
            indexView(graph);
        } catch (RuntimeException | Error e) {
            viewIndexes.remove(graph.getView());
            throw e;
        }

        return viewIndex;
    }

    public void deleteViewIndex(Graph graph) {
        if (graph.getView().isMainView()) {
            throw new IllegalArgumentException("Can't delete a view index for the main view");
        }
        if (viewIndexes == null) {
            return;
        }
        lock();
        try {
            TimeIndexImpl index = viewIndexes.remove(graph.getView());
            if (index != null) {
                index.clear();
            }
        } finally {
            unlock();
        }
    }

    public void indexView(Graph graph) {
        if (viewIndexes == null) {
            return;
        }
        graph.readLock();
        lock();
        try {
            TimeIndexImpl viewIndex = viewIndexes.get(graph.getView());
            if (viewIndex != null) {
                ElementIterable<?> elements = null;

                if (elementType.equals(Node.class)) {
                    elements = graph.getNodes();
                } else if (elementType.equals(Edge.class)) {
                    elements = graph.getEdges();
                }

                if (elements != null) {
                    Iterator<T> iterator = (Iterator<T>) elements.iterator();
                    // The iterator holds a graph read lock until it is exhausted
                    boolean exhausted = false;
                    try {
                        while (iterator.hasNext()) {
                            Element element = iterator.next();
                            S set = getTimeSet(element);
                            if (set != null) {
                                K[] ts = set.toArray();
                                int tsLength = ts.length;
                                for (int i = 0; i < tsLength; i++) {
                                    Integer timestamp = timeSortedMap.get(ts[i]);
                                    if (timestamp != null) {
                                        viewIndex.add(timestamp, element);
                                    }
                                }
                            }
                        }
                        exhausted = true;
                    } finally {
                        if (!exhausted) {
                            elements.doBreak();
                        }
                    }
                }
            }
        } finally {
            unlock();
            graph.readUnlock();
        }
    }

    public void indexInView(T element, GraphView view) {
        if (viewIndexes == null) {
            return;
        }
        lock();
        try {
            TimeIndexImpl viewIndex = viewIndexes.get(view);
            if (viewIndex != null) {
                S set = getTimeSet(element);
                if (set != null) {
                    K[] ts = set.toArray();
                    int tsLength = ts.length;
                    for (int i = 0; i < tsLength; i++) {
                        Integer timestampIndex = timeSortedMap.get(ts[i]);
                        if (timestampIndex != null) {
                            viewIndex.add(timestampIndex, element);
                        }
                    }
                }
            }
        } finally {
            unlock();
        }
    }

    public void clearInView(T element, GraphView view) {
        if (viewIndexes == null) {
            return;
        }
        lock();
        try {
            TimeIndexImpl viewIndex = viewIndexes.get(view);
            if (viewIndex != null) {
                S set = getTimeSet(element);
                if (set != null) {
                    K[] ts = set.toArray();
                    int tsLength = ts.length;
                    for (int i = 0; i < tsLength; i++) {
                        Integer timestampIndex = timeSortedMap.get(ts[i]);
                        if (timestampIndex != null) {
                            viewIndex.remove(timestampIndex, element);
                        }
                    }
                }
            }
        } finally {
            unlock();
        }
    }

    public void clear(GraphView view) {
        if (viewIndexes == null) {
            return;
        }
        lock();
        try {
            TimeIndexImpl viewIndex = viewIndexes.get(view);
            if (viewIndex != null) {
                viewIndex.clear();
            }
        } finally {
            unlock();
        }
    }

    public boolean hasIndex() {
        return mainIndex != null;
    }

    private S getTimeSet(Element element) {
        Object[] attributes = ((ElementImpl) element).attributes.getBackingArray();
        if (GraphStoreConfiguration.ENABLE_ELEMENT_TIME_SET && GraphStoreConfiguration.ELEMENT_TIMESET_INDEX < attributes.length) {
            return (S) attributes[GraphStoreConfiguration.ELEMENT_TIMESET_INDEX];
        }
        return null;
    }

    private void checkTimeIndex(Integer timeIndex) {
        if (timeIndex == null) {
            throw new IllegalArgumentException("Unknown time index");
        }
    }

    protected void ensureArraySize(int index) {
        if (index >= countMap.length) {
            int newSize = Math.min(Math
                    .max(index + 1, (int) (index * GraphStoreConfiguration.TIMESTAMP_STORE_GROWING_FACTOR)), Integer.MAX_VALUE);
            int[] newArray = new int[newSize];
            System.arraycopy(countMap, 0, newArray, 0, countMap.length);
            countMap = newArray;
        }
    }

    public int deepHashCode() {
        int hash = 3;
        hash = 29 * hash + elementType.hashCode();
        for (Map.Entry<K, Integer> entry : timeSortedMap.entrySet()) {
            hash = 29 * hash + entry.getKey().hashCode();
            hash = 29 * hash + entry.getValue().hashCode();
            hash = 29 * hash + countMap[entry.getValue()];
        }
        return hash;
    }

    public boolean deepEquals(TimeIndexStore obj) {
        if (obj == null) {
            return false;
        }
        if (!obj.getClass().equals(getClass())) {
            return false;
        }
        TimeIndexStore other = obj;
        if (!other.elementType.equals(elementType)) {
            return false;
        }
        if (!MapDeepEquals.mapDeepEquals(timeSortedMap, other.timeSortedMap)) {
            return false;
        }
        int[] otherCountMap = other.countMap;
        for (Integer k : timeSortedMap.values()) {
            if (otherCountMap[k] != countMap[k]) {
                return false;
            }
        }
        return true;
    }

    private void lock() {
        if (lock != null) {
            lock.lock();
        }
    }

    private void unlock() {
        if (lock != null) {
            lock.unlock();
        }
    }
}
