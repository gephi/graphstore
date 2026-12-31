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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import org.gephi.graph.api.DirectedSubgraph;
import org.gephi.graph.api.Edge;
import org.gephi.graph.api.Element;
import org.gephi.graph.api.Graph;
import org.gephi.graph.api.GraphView;
import org.gephi.graph.api.Interval;
import org.gephi.graph.api.Node;
import org.gephi.graph.api.UndirectedSubgraph;
import org.gephi.graph.impl.EdgeStore.EdgeInOutIterator;

public class GraphViewImpl implements GraphView {

    // Data
    protected final GraphStore graphStore;
    protected final boolean nodeView;
    protected final boolean edgeView;
    protected final GraphAttributesImpl attributes;
    protected BitSet nodeBitVector;
    protected BitSet edgeBitVector;
    protected volatile int storeId = GraphViewStore.NULL_VIEW;
    // Version
    protected final GraphVersion version;
    protected final List<GraphObserverImpl> observers;
    // Decorators
    protected final GraphViewDecorator directedDecorator;
    protected final GraphViewDecorator undirectedDecorator;
    // Stats
    protected int nodeCount;
    protected int edgeCount;
    protected volatile int[] typeCounts;
    protected int[] mutualEdgeTypeCounts;
    protected int mutualEdgesCount;
    // Counts seen by the undirected graph (mutual pairs counted once), each written once per mutation
    protected int undirectedEdgeCount;
    protected volatile int[] undirectedTypeCounts;
    // Dynamic
    protected Interval interval;
    // Parallel edges, built on read for the edge stamp, which moves when the view's edges change or are reordered
    protected int edgeStamp;
    protected volatile ParallelEdges parallelEdges;
    private final Object parallelEdgesMonitor = new Object();

    public GraphViewImpl(final GraphStore store, boolean nodes, boolean edges) {
        this.graphStore = store;
        this.nodeView = nodes;
        this.edgeView = edges;
        this.attributes = new GraphAttributesImpl();
        if (nodes) {
            this.nodeBitVector = new BitSet(store.nodeStore.maxStoreId());
        } else {
            this.nodeBitVector = null;
        }
        this.edgeBitVector = new BitSet(store.edgeStore.maxStoreId());
        this.typeCounts = new int[GraphStoreConfiguration.VIEW_DEFAULT_TYPE_COUNT];
        this.mutualEdgeTypeCounts = new int[GraphStoreConfiguration.VIEW_DEFAULT_TYPE_COUNT];
        this.undirectedTypeCounts = new int[GraphStoreConfiguration.VIEW_DEFAULT_TYPE_COUNT];

        this.directedDecorator = new GraphViewDecorator(graphStore, this, false);
        this.undirectedDecorator = new GraphViewDecorator(graphStore, this, true);
        this.version = graphStore.version != null ? new GraphVersion(directedDecorator) : null;
        this.observers = graphStore.version != null ? new ArrayList<>() : null;
        this.interval = Interval.INFINITY_INTERVAL;
    }

    public GraphViewImpl(final GraphStore store, Predicate<Node> nodePredicate, Predicate<Edge> edgePredicate) {
        this(store, nodePredicate != null, edgePredicate != null);

        // Fill - optimized with iterators and manual counting
        if (nodePredicate != null) {
            int count = 0;
            for (Node node : graphStore.nodeStore) {
                if (nodePredicate.test(node)) {
                    nodeBitVector.set(node.getStoreId());
                    count++;
                }
            }
            nodeCount = count;
            incrementNodeVersion();
        }

        // Process edges with iterator
        int count = 0;
        for (Edge edge : graphStore.edgeStore) {
            // Cache store IDs
            int sourceId = edge.getSource().getStoreId();
            int targetId = edge.getTarget().getStoreId();

            // Filter by node predicate if needed
            if (nodePredicate != null && (!nodeBitVector.get(sourceId) || !nodeBitVector.get(targetId))) {
                continue;
            }

            // Filter by edge predicate if needed
            if (edgePredicate != null && !edgePredicate.test(edge)) {
                continue;
            }

            edgeBitVector.set(edge.getStoreId());
            int type = edge.getType();
            ensureTypeCountArrayCapacity(type);
            typeCounts[type]++;
            count++;

            // The bits are set in store order: a pair is counted once, with its second edge
            if (containsMutual((EdgeImpl) edge)) {
                mutualEdgeTypeCounts[type]++;
                mutualEdgesCount++;
            }
        }
        edgeCount = count;
        updateUndirectedEdgeCounts();
    }

    public GraphViewImpl(final GraphViewImpl view, boolean nodes, boolean edges) {
        this.graphStore = view.graphStore;
        this.nodeView = nodes;
        this.edgeView = edges;
        this.attributes = new GraphAttributesImpl();
        if (nodes && view.nodeView) {
            this.nodeBitVector = (BitSet) view.nodeBitVector.clone();
            this.nodeCount = view.nodeCount;
        } else if (nodes) {
            // The copied view doesn't filter nodes, so it contains all of them
            this.nodeBitVector = new BitSet(graphStore.nodeStore.maxStoreId());
            for (Node node : graphStore.nodeStore) {
                nodeBitVector.set(node.getStoreId());
            }
            this.nodeCount = graphStore.nodeStore.size();
        } else {
            this.nodeBitVector = null;
        }
        this.edgeCount = view.edgeCount;
        this.edgeBitVector = (BitSet) view.edgeBitVector.clone();
        this.typeCounts = new int[view.typeCounts.length];
        System.arraycopy(view.typeCounts, 0, typeCounts, 0, view.typeCounts.length);
        this.mutualEdgeTypeCounts = new int[view.mutualEdgeTypeCounts.length];
        System.arraycopy(view.mutualEdgeTypeCounts, 0, mutualEdgeTypeCounts, 0, view.mutualEdgeTypeCounts.length);
        this.mutualEdgesCount = view.mutualEdgesCount;
        updateUndirectedEdgeCounts();
        this.directedDecorator = new GraphViewDecorator(graphStore, this, false);
        this.undirectedDecorator = new GraphViewDecorator(graphStore, this, true);
        this.version = graphStore.version != null ? new GraphVersion(directedDecorator) : null;
        this.observers = graphStore.version != null ? new ArrayList<>() : null;
        this.interval = view.interval;
    }

    protected DirectedSubgraph getDirectedGraph() {
        return directedDecorator;
    }

    protected UndirectedSubgraph getUndirectedGraph() {
        return undirectedDecorator;
    }

    public boolean addNode(final Node node) {
        checkNodeView();

        NodeImpl nodeImpl = (NodeImpl) node;
        graphStore.nodeStore.checkNodeExists(nodeImpl);

        int id = nodeImpl.storeId;
        boolean isSet = nodeBitVector.get(id);
        if (!isSet) {
            nodeBitVector.set(id);
            nodeCount++;
            incrementNodeVersion();

            IndexStore<Node> indexStore = graphStore.nodeTable.store.indexStore;
            if (indexStore != null) {
                indexStore.indexInView(nodeImpl, this);
            }
            TimeIndexStore timeIndexStore = graphStore.timeStore.nodeIndexStore;
            if (timeIndexStore != null) {
                timeIndexStore.indexInView(nodeImpl, this);
            }

            if (nodeView && !edgeView) {
                // Add edges
                EdgeInOutIterator itr = graphStore.edgeStore.edgeIterator(node, false);
                while (itr.hasNext()) {
                    EdgeImpl edge = itr.next();
                    NodeImpl opposite = edge.source == nodeImpl ? edge.target : edge.source;
                    if (nodeBitVector.get(opposite.getStoreId())) {
                        // Add edge
                        int edgeid = edge.storeId;
                        boolean edgeisSet = edgeBitVector.get(edgeid);
                        if (!edgeisSet) {
                            addEdge(edge);
                        }
                        // End
                    }
                }
            }
            return true;
        }
        return false;
    }

    public boolean addAllNodes(final Collection<? extends Node> nodes) {
        checkNodeView();

        if (!nodes.isEmpty()) {
            Iterator<? extends Node> nodeItr = nodes.iterator();
            boolean changed = false;
            while (nodeItr.hasNext()) {
                Node node = nodeItr.next();
                checkValidNodeObject(node);
                if (addNode(node)) {
                    changed = true;
                }
            }
            return changed;
        }
        return false;
    }

    public boolean addEdge(final Edge edge) {
        checkEdgeView();

        EdgeImpl edgeImpl = (EdgeImpl) edge;
        graphStore.edgeStore.checkEdgeExists(edgeImpl);

        int id = edgeImpl.storeId;
        boolean isSet = edgeBitVector.get(id);
        if (!isSet) {
            checkIncidentNodesExists(edgeImpl);

            addEdge(edgeImpl);
            return true;
        }
        return false;
    }

    public boolean addAllEdges(final Collection<? extends Edge> edges) {
        checkEdgeView();

        if (!edges.isEmpty()) {
            Iterator<? extends Edge> edgeItr = edges.iterator();
            boolean changed = false;
            while (edgeItr.hasNext()) {
                Edge edge = edgeItr.next();
                checkValidEdgeObject(edge);
                if (addEdge(edge)) {
                    changed = true;
                }
            }
            return changed;
        }
        return false;
    }

    public boolean removeNode(final Node node) {
        checkNodeView();

        NodeImpl nodeImpl = (NodeImpl) node;
        graphStore.nodeStore.checkNodeExists(nodeImpl);

        int id = nodeImpl.storeId;
        boolean isSet = nodeBitVector.get(id);
        if (isSet) {
            nodeBitVector.clear(id);
            nodeCount--;
            incrementNodeVersion();

            IndexStore<Node> indexStore = graphStore.nodeTable.store.indexStore;
            if (indexStore != null) {
                indexStore.clearInView(nodeImpl, this);
            }
            TimeIndexStore timeIndexStore = graphStore.timeStore.nodeIndexStore;
            if (timeIndexStore != null) {
                timeIndexStore.clearInView(nodeImpl, this);
            }

            // Remove edges
            EdgeInOutIterator itr = graphStore.edgeStore.edgeIterator(node, false);
            while (itr.hasNext()) {
                EdgeImpl edgeImpl = itr.next();

                int edgeId = edgeImpl.storeId;
                boolean edgeSet = edgeBitVector.get(edgeId);
                if (edgeSet) {
                    removeEdge(edgeImpl);
                }
            }
            return true;
        }
        return false;
    }

    public boolean removeNodeAll(final Collection<? extends Node> nodes) {
        if (!nodes.isEmpty()) {
            Iterator<? extends Node> nodeItr = nodes.iterator();
            boolean changed = false;
            while (nodeItr.hasNext()) {
                Node node = nodeItr.next();
                checkValidNodeObject(node);
                if (removeNode(node)) {
                    changed = true;
                }
            }
            return changed;
        }
        return false;
    }

    public boolean retainNodes(final Collection<? extends Node> c) {
        if (nodeView) {
            if (!c.isEmpty()) {
                // Build BitSet of nodes to retain
                BitSet retainSet = new BitSet(graphStore.nodeStore.maxStoreId());
                for (Node o : c) {
                    checkValidNodeObject(o);
                    retainSet.set(o.getStoreId());
                }

                // Find nodes to remove: nodes in this view but NOT in retain set
                // This is equivalent to: nodeBitVector AND NOT retainSet
                BitSet nodesToRemove = (BitSet) nodeBitVector.clone();
                nodesToRemove.andNot(retainSet);

                if (nodesToRemove.isEmpty()) {
                    return false;
                }

                // Bulk remove nodes
                bulkRemoveNodes(nodesToRemove);
                return true;
            } else if (nodeCount != 0) {
                clear();
                return true;
            }
        }
        return false;
    }

    public boolean retainEdges(final Collection<? extends Edge> c) {
        if (edgeView) {
            if (!c.isEmpty()) {
                // Build BitSet of edges to retain
                BitSet retainSet = new BitSet(graphStore.edgeStore.maxStoreId());
                for (Edge o : c) {
                    checkValidEdgeObject(o);
                    retainSet.set(o.getStoreId());
                }

                // Find edges to remove: edges in this view but NOT in retain set
                // This is equivalent to: edgeBitVector AND NOT retainSet
                BitSet edgesToRemove = (BitSet) edgeBitVector.clone();
                edgesToRemove.andNot(retainSet);

                if (edgesToRemove.isEmpty()) {
                    return false;
                }

                // Bulk remove edges
                bulkRemoveEdges(edgesToRemove);
                return true;
            } else if (edgeCount != 0) {
                clearEdges();
                return true;
            }
        }
        return false;
    }

    public boolean removeEdge(final Edge edge) {
        checkEdgeView();

        EdgeImpl edgeImpl = (EdgeImpl) edge;
        graphStore.edgeStore.checkEdgeExists(edgeImpl);

        int id = edgeImpl.storeId;
        boolean isSet = edgeBitVector.get(id);
        if (isSet) {
            removeEdge(edgeImpl);

            return true;
        }
        return false;
    }

    public boolean removeEdgeAll(final Collection<? extends Edge> edges) {
        checkEdgeView();

        if (!edges.isEmpty()) {
            Iterator<? extends Edge> edgeItr = edges.iterator();
            boolean changed = false;
            while (edgeItr.hasNext()) {
                Edge edge = edgeItr.next();
                checkValidEdgeObject(edge);
                if (removeEdge(edge)) {
                    changed = true;
                }
            }
            return changed;
        }
        return false;
    }

    public void clear() {
        if (nodeCount > 0) {
            incrementNodeVersion();
        }
        // The bits can disagree with edgeCount after a load
        edgeStamp++;
        if (edgeCount > 0) {
            incrementEdgeVersion();
        }
        if (nodeView) {
            nodeBitVector.clear();
        }
        edgeBitVector.clear();
        nodeCount = 0;
        edgeCount = 0;
        typeCounts = new int[GraphStoreConfiguration.VIEW_DEFAULT_TYPE_COUNT];
        mutualEdgeTypeCounts = new int[GraphStoreConfiguration.VIEW_DEFAULT_TYPE_COUNT];
        mutualEdgesCount = 0;
        updateUndirectedEdgeCounts();

        if (nodeView) {
            IndexStore<Node> nodeIndexStore = graphStore.nodeTable.store.indexStore;
            if (nodeIndexStore != null) {
                nodeIndexStore.clear(this);
            }
            TimeIndexStore nodeTimeIndexStore = graphStore.timeStore.nodeIndexStore;
            if (nodeTimeIndexStore != null) {
                nodeTimeIndexStore.clear(this);
            }
        }
        IndexStore<Edge> edgeIndexStore = graphStore.edgeTable.store.indexStore;
        if (edgeIndexStore != null) {
            edgeIndexStore.clear(this);
        }
        TimeIndexStore edgeTimeIndexStore = graphStore.timeStore.edgeIndexStore;
        if (edgeTimeIndexStore != null) {
            edgeTimeIndexStore.clear(this);
        }
    }

    public void clearEdges() {
        // The bits can disagree with edgeCount after a load
        edgeStamp++;
        if (edgeCount > 0) {
            incrementEdgeVersion();
        }
        edgeBitVector.clear();
        edgeCount = 0;
        typeCounts = new int[GraphStoreConfiguration.VIEW_DEFAULT_TYPE_COUNT];
        mutualEdgeTypeCounts = new int[GraphStoreConfiguration.VIEW_DEFAULT_TYPE_COUNT];
        mutualEdgesCount = 0;
        updateUndirectedEdgeCounts();

        IndexStore<Edge> edgeIndexStore = graphStore.edgeTable.store.indexStore;
        if (edgeIndexStore != null) {
            edgeIndexStore.clear(this);
        }
        TimeIndexStore edgeTimeIndexStore = graphStore.timeStore.edgeIndexStore;
        if (edgeTimeIndexStore != null) {
            edgeTimeIndexStore.clear(this);
        }
    }

    public void fill() {
        if (nodeView) {
            nodeBitVector.set(0, graphStore.nodeStore.maxStoreId(), true);
            graphStore.nodeStore.clearFreeStoreIds(nodeBitVector);
            this.nodeCount = graphStore.nodeStore.size();
        }
        edgeBitVector.set(0, graphStore.edgeStore.maxStoreId());
        graphStore.edgeStore.clearFreeStoreIds(edgeBitVector);

        this.edgeCount = graphStore.edgeStore.size();
        int typeLength = graphStore.edgeStore.typeSize.length;
        this.typeCounts = new int[typeLength];
        System.arraycopy(graphStore.edgeStore.typeSize, 0, this.typeCounts, 0, typeLength);
        this.mutualEdgeTypeCounts = new int[graphStore.edgeStore.mutualEdgesTypeSize.length];
        System.arraycopy(graphStore.edgeStore.mutualEdgesTypeSize, 0, this.mutualEdgeTypeCounts, 0, this.mutualEdgeTypeCounts.length);
        this.mutualEdgesCount = graphStore.edgeStore.mutualEdgesSize;
        updateUndirectedEdgeCounts();

        if (edgeCount > 0) {
            incrementEdgeVersion();
        }
        if (nodeCount > 0) {
            incrementNodeVersion();
        }

        if (nodeView) {
            IndexStore<Node> nodeIndexStore = graphStore.nodeTable.store.indexStore;
            if (nodeIndexStore != null) {
                nodeIndexStore.clear(directedDecorator.view);
                nodeIndexStore.indexView(directedDecorator);
            }
            TimeIndexStore nodeTimeIndexStore = graphStore.timeStore.nodeIndexStore;
            if (nodeTimeIndexStore != null) {
                nodeTimeIndexStore.indexView(directedDecorator);
            }
        }
        IndexStore<Edge> edgeIndexStore = graphStore.edgeTable.store.indexStore;
        if (edgeIndexStore != null) {
            edgeIndexStore.clear(directedDecorator.view);
            edgeIndexStore.indexView(directedDecorator);
        }
        TimeIndexStore edgeTimeIndexStore = graphStore.timeStore.edgeIndexStore;
        if (edgeTimeIndexStore != null) {
            edgeTimeIndexStore.indexView(directedDecorator);
        }
    }

    public boolean containsNode(final Node node) {
        if (!nodeView) {
            return true;
        }
        return nodeBitVector.get(node.getStoreId());
    }

    public boolean containsEdge(final Edge edge) {
        return edgeBitVector.get(edge.getStoreId());
    }

    // Like containsNode and containsEdge, but reads the store id once and is false for an element removed meanwhile
    boolean containsElement(final Element element) {
        if (element instanceof Node) {
            int storeId = ((NodeImpl) element).getStoreId();
            return storeId != NodeStore.NULL_ID && (!nodeView || nodeBitVector.get(storeId));
        }
        int storeId = ((EdgeImpl) element).getStoreId();
        return storeId != EdgeStore.NULL_ID && edgeBitVector.get(storeId);
    }

    public void intersection(final GraphViewImpl otherView) {
        BitSet edgeOtherBitVector = otherView.edgeBitVector;

        // An edge-only view contains all the nodes, so only the nodes of a node view can be removed
        if (nodeView && otherView.nodeView) {
            BitSet nodeOtherBitVector = otherView.nodeBitVector;

            // Find nodes to remove: nodes in this view but NOT in other view
            BitSet nodesToRemove = (BitSet) nodeBitVector.clone();
            nodesToRemove.andNot(nodeOtherBitVector);

            if (!nodesToRemove.isEmpty()) {
                // Bulk remove nodes
                bulkRemoveNodes(nodesToRemove);
            }
        }

        if (edgeView) {
            // Find edges to remove: edges in this view but NOT in other view
            BitSet edgesToRemove = (BitSet) edgeBitVector.clone();
            edgesToRemove.andNot(edgeOtherBitVector);

            if (!edgesToRemove.isEmpty()) {
                // Bulk remove edges
                bulkRemoveEdges(edgesToRemove);
            }
        }
    }

    public void union(final GraphViewImpl otherView) {
        BitSet edgeOtherBitVector = otherView.edgeBitVector;

        if (nodeView) {
            BitSet nodeOtherBitVector = otherView.nodeView ? otherView.nodeBitVector : allNodeBitVector();

            // Find nodes to add: nodes in other view but NOT in this view
            BitSet nodesToAdd = (BitSet) nodeOtherBitVector.clone();
            nodesToAdd.andNot(nodeBitVector);

            if (!nodesToAdd.isEmpty()) {
                // Bulk add nodes
                bulkAddNodes(nodesToAdd);
            }
        }

        if (edgeView) {
            // Find edges to add: edges in other view but NOT in this view
            BitSet edgesToAdd = (BitSet) edgeOtherBitVector.clone();
            edgesToAdd.andNot(edgeBitVector);

            if (!edgesToAdd.isEmpty()) {
                // Bulk add edges
                bulkAddEdges(edgesToAdd);
            }
        }
    }

    // An edge-only view contains all the nodes
    private BitSet allNodeBitVector() {
        BitSet bitVector = new BitSet();
        bitVector.set(0, graphStore.nodeStore.maxStoreId());
        graphStore.nodeStore.clearFreeStoreIds(bitVector);
        return bitVector;
    }

    public void not() {
        // Flip node bits if this is a node view
        if (nodeView) {
            nodeBitVector.flip(0, graphStore.nodeStore.maxStoreId());
            graphStore.nodeStore.clearFreeStoreIds(nodeBitVector);
            this.nodeCount = graphStore.nodeStore.size() - this.nodeCount;
            incrementNodeVersion();
        }

        // Flip edge bits
        edgeBitVector.flip(0, graphStore.edgeStore.maxStoreId());
        graphStore.edgeStore.clearFreeStoreIds(edgeBitVector);

        // Invert the edge and type counts (including types that weren't in the view before) in locals,
        // published once the edges with invalid endpoints are removed
        int newEdgeCount = graphStore.edgeStore.size() - this.edgeCount;
        int[] storeTypeSize = graphStore.edgeStore.typeSize;
        int[] newTypeCounts = new int[Math.max(typeCounts.length, storeTypeSize.length)];
        for (int i = 0; i < storeTypeSize.length; i++) {
            newTypeCounts[i] = storeTypeSize[i] - (i < typeCounts.length ? typeCounts[i] : 0);
        }

        incrementEdgeVersion();

        // If node view is enabled, remove edges with invalid endpoints
        // Optimization: Only iterate through edges that are NOW in the view (after
        // flip)
        // instead of all edges in the store
        if (nodeView) {
            BitSet edgesToRemove = new BitSet();

            // Iterate only over edges that are set in the view (much faster for sparse
            // views)
            for (int edgeId = edgeBitVector.nextSetBit(0); edgeId >= 0; edgeId = edgeBitVector.nextSetBit(edgeId + 1)) {
                EdgeImpl edge = getEdge(edgeId);
                if (edge == null) {
                    // SAFETY: Edge no longer exists in store
                    edgesToRemove.set(edgeId);
                    continue;
                }
                // Check if both endpoints are in the node view
                if (!nodeBitVector.get(edge.source.storeId) || !nodeBitVector.get(edge.target.storeId)) {
                    edgesToRemove.set(edgeId);
                }
            }

            // Bulk remove invalid edges
            if (!edgesToRemove.isEmpty()) {
                newEdgeCount -= bulkRemoveEdgesForNot(edgesToRemove, newTypeCounts);
            }
        }
        typeCounts = newTypeCounts;
        edgeCount = newEdgeCount;

        // A mutual pair can be split between the view and its complement, so count the pairs again
        recountMutualEdges();
        updateUndirectedEdgeCounts();

        // Rebuild indexes (necessary for NOT operation as the view content has
        // completely changed)
        if (nodeView) {
            IndexStore<Node> nodeIndexStore = graphStore.nodeTable.store.indexStore;
            if (nodeIndexStore != null) {
                nodeIndexStore.clear(directedDecorator.view);
                nodeIndexStore.indexView(directedDecorator);
            }
            TimeIndexStore nodeTimeIndexStore = graphStore.timeStore.nodeIndexStore;
            if (nodeTimeIndexStore != null) {
                nodeTimeIndexStore.clear(directedDecorator.view);
                nodeTimeIndexStore.indexView(directedDecorator);
            }
        }
        IndexStore<Edge> edgeIndexStore = graphStore.edgeTable.store.indexStore;
        if (edgeIndexStore != null) {
            edgeIndexStore.clear(directedDecorator.view);
            edgeIndexStore.indexView(directedDecorator);
        }
        TimeIndexStore edgeTimeIndexStore = graphStore.timeStore.edgeIndexStore;
        if (edgeTimeIndexStore != null) {
            edgeTimeIndexStore.clear(directedDecorator.view);
            edgeTimeIndexStore.indexView(directedDecorator);
        }
    }

    public void addEdgeInNodeView(EdgeImpl edge) {
        if (nodeBitVector.get(edge.source.getStoreId()) && nodeBitVector.get(edge.target.getStoreId())) {
            incrementEdgeVersion();

            addEdge(edge);
        }
    }

    // Called for every view when the edge is removed from the store, whether or not the view has edges enabled
    public void removeEdgeFromStore(EdgeImpl edge) {
        if (edgeBitVector.get(edge.storeId)) {
            removeEdge(edge);
        }
    }

    /**
     * Bulk remove nodes from the view. This is more efficient than removing nodes one by one as it batches index
     * updates and increments version only once.
     */
    private void bulkRemoveNodes(BitSet nodesToRemove) {
        // First pass: collect all edges to remove (incident to removed nodes)
        BitSet edgesToRemove = new BitSet();
        for (int nodeId = nodesToRemove.nextSetBit(0); nodeId >= 0; nodeId = nodesToRemove.nextSetBit(nodeId + 1)) {
            NodeImpl node = getNode(nodeId);
            if (node == null) {
                continue; // SAFETY: Node was removed from store (storeId reused or deleted)
            }

            EdgeInOutIterator itr = graphStore.edgeStore.edgeIterator(node, false);
            while (itr.hasNext()) {
                EdgeImpl edge = itr.next();
                int edgeId = edge.storeId;
                if (edgeBitVector.get(edgeId)) {
                    edgesToRemove.set(edgeId);
                }
            }
        }

        // Remove edges in bulk
        if (!edgesToRemove.isEmpty()) {
            bulkRemoveEdges(edgesToRemove);
        }

        // Update node bit vector
        int removedCount = nodesToRemove.cardinality();
        nodeBitVector.andNot(nodesToRemove);
        nodeCount -= removedCount;
        incrementNodeVersion();

        // Bulk update indexes
        IndexStore<Node> indexStore = graphStore.nodeTable.store.indexStore;
        TimeIndexStore timeIndexStore = graphStore.timeStore.nodeIndexStore;

        if (indexStore != null || timeIndexStore != null) {
            for (int i = nodesToRemove.nextSetBit(0); i >= 0; i = nodesToRemove.nextSetBit(i + 1)) {
                NodeImpl node = getNode(i);
                if (node != null) { // SAFETY: Skip if node no longer exists
                    if (indexStore != null) {
                        indexStore.clearInView(node, this);
                    }
                    if (timeIndexStore != null) {
                        timeIndexStore.clearInView(node, this);
                    }
                }
            }
        }
    }

    /**
     * Bulk add nodes to the view. This is more efficient than adding nodes one by one as it batches index updates and
     * increments version only once.
     */
    private void bulkAddNodes(BitSet nodesToAdd) {
        // Update node bit vector
        int addedCount = nodesToAdd.cardinality();
        nodeBitVector.or(nodesToAdd);
        nodeCount += addedCount;
        incrementNodeVersion();

        // Bulk update indexes
        IndexStore<Node> indexStore = graphStore.nodeTable.store.indexStore;
        TimeIndexStore timeIndexStore = graphStore.timeStore.nodeIndexStore;

        if (indexStore != null || timeIndexStore != null) {
            for (int i = nodesToAdd.nextSetBit(0); i >= 0; i = nodesToAdd.nextSetBit(i + 1)) {
                NodeImpl node = getNode(i);
                if (node != null) { // SAFETY: Skip if node no longer exists
                    if (indexStore != null) {
                        indexStore.indexInView(node, this);
                    }
                    if (timeIndexStore != null) {
                        timeIndexStore.indexInView(node, this);
                    }
                }
            }
        }

        // If nodeView && !edgeView, add edges between newly added nodes and existing
        // nodes
        if (nodeView && !edgeView) {
            BitSet edgesToAdd = new BitSet();
            for (int nodeId = nodesToAdd.nextSetBit(0); nodeId >= 0; nodeId = nodesToAdd.nextSetBit(nodeId + 1)) {
                NodeImpl node = getNode(nodeId);
                if (node == null) {
                    continue; // SAFETY: Skip if node no longer exists
                }

                EdgeInOutIterator itr = graphStore.edgeStore.edgeIterator(node, false);
                while (itr.hasNext()) {
                    EdgeImpl edge = itr.next();
                    NodeImpl opposite = edge.source == node ? edge.target : edge.source;
                    // Check if opposite node is in view and edge is not already in view
                    if (nodeBitVector.get(opposite.storeId) && !edgeBitVector.get(edge.storeId)) {
                        edgesToAdd.set(edge.storeId);
                    }
                }
            }

            if (!edgesToAdd.isEmpty()) {
                bulkAddEdges(edgesToAdd);
            }
        }
    }

    /**
     * Bulk remove edges from the view. This is more efficient than removing edges one by one as it updates stats in
     * bulk and increments version only once.
     */
    private void bulkRemoveEdges(BitSet edgesToRemove) {
        // Update edge bit vector
        int removedCount = edgesToRemove.cardinality();
        edgeBitVector.andNot(edgesToRemove);

        // Update type counts in a copy, published once, and mutual edge counts
        int[] counts = typeCounts.clone();
        for (int i = edgesToRemove.nextSetBit(0); i >= 0; i = edgesToRemove.nextSetBit(i + 1)) {
            EdgeImpl edge = getEdge(i);
            if (edge == null) {
                continue; // SAFETY: Edge was removed from store (storeId reused or deleted)
            }

            int type = edge.type;
            ensureTypeCountArrayCapacity(type);
            if (counts.length < typeCounts.length) {
                counts = Arrays.copyOf(counts, typeCounts.length);
            }
            counts[type]--;

            if (edge.isMutual()) {
                int mutualId = edge.mutualId;
                // The bits are already cleared: a pair removed together is counted once
                if (edgeBitVector.get(mutualId) || (edgesToRemove.get(mutualId) && edge.storeId < mutualId)) {
                    mutualEdgeTypeCounts[type]--;
                    mutualEdgesCount--;
                }
            }
        }
        typeCounts = counts;
        edgeCount -= removedCount;
        updateUndirectedEdgeCounts();

        incrementEdgeVersion();

        // Bulk update indexes
        IndexStore<Edge> indexStore = graphStore.edgeTable.store.indexStore;
        TimeIndexStore timeIndexStore = graphStore.timeStore.edgeIndexStore;

        if (indexStore != null || timeIndexStore != null) {
            for (int i = edgesToRemove.nextSetBit(0); i >= 0; i = edgesToRemove.nextSetBit(i + 1)) {
                EdgeImpl edge = getEdge(i);
                if (edge != null) { // SAFETY: Skip if edge no longer exists
                    if (indexStore != null) {
                        indexStore.clearInView(edge, this);
                    }
                    if (timeIndexStore != null) {
                        timeIndexStore.clearInView(edge, this);
                    }
                }
            }
        }
    }

    /**
     * Bulk add edges to the view. This is more efficient than adding edges one by one as it updates stats in bulk and
     * increments version only once.
     */
    private void bulkAddEdges(BitSet edgesToAdd) {
        // Update edge bit vector
        int addedCount = edgesToAdd.cardinality();
        edgeBitVector.or(edgesToAdd);

        // Update type counts in a copy, published once, and mutual edge counts
        int[] counts = typeCounts.clone();
        for (int i = edgesToAdd.nextSetBit(0); i >= 0; i = edgesToAdd.nextSetBit(i + 1)) {
            EdgeImpl edge = getEdge(i);
            if (edge == null) {
                continue; // SAFETY: Skip if edge no longer exists in store
            }

            int type = edge.type;
            ensureTypeCountArrayCapacity(type);
            if (counts.length < typeCounts.length) {
                counts = Arrays.copyOf(counts, typeCounts.length);
            }
            counts[type]++;

            if (edge.isMutual()) {
                int mutualId = edge.mutualId;
                // The bits are already set: a pair added together is counted once
                if (edgeBitVector.get(mutualId) && (!edgesToAdd.get(mutualId) || edge.storeId < mutualId)) {
                    mutualEdgeTypeCounts[type]++;
                    mutualEdgesCount++;
                }
            }
        }
        typeCounts = counts;
        edgeCount += addedCount;
        updateUndirectedEdgeCounts();

        incrementEdgeVersion();

        // Bulk update indexes
        IndexStore<Edge> indexStore = graphStore.edgeTable.store.indexStore;
        TimeIndexStore timeIndexStore = graphStore.timeStore.edgeIndexStore;

        if (indexStore != null || timeIndexStore != null) {
            for (int i = edgesToAdd.nextSetBit(0); i >= 0; i = edgesToAdd.nextSetBit(i + 1)) {
                EdgeImpl edge = getEdge(i);
                if (edge != null) { // SAFETY: Skip if edge no longer exists
                    if (indexStore != null) {
                        indexStore.indexInView(edge, this);
                    }
                    if (timeIndexStore != null) {
                        timeIndexStore.indexInView(edge, this);
                    }
                }
            }
        }
    }

    /**
     * Special bulk remove for the not() operation. This updates the bit vector and the given type counts, and returns
     * the number of removed edges. It does NOT increment version or update indexes (those are handled separately in
     * not()).
     */
    private int bulkRemoveEdgesForNot(BitSet edgesToRemove, int[] counts) {
        // Update edge bit vector
        int removedCount = edgesToRemove.cardinality();
        edgeBitVector.andNot(edgesToRemove);

        // Update type counts, mutual edges are counted again by not()
        for (int i = edgesToRemove.nextSetBit(0); i >= 0; i = edgesToRemove.nextSetBit(i + 1)) {
            EdgeImpl edge = getEdge(i);
            if (edge == null) {
                continue; // SAFETY: Skip if edge no longer exists in store
            }
            counts[edge.type]--;
        }
        // Note: Version increment and index updates are handled by the caller (not()
        // method)
        return removedCount;
    }

    // Counts each mutual pair whose two edges are in the view once
    void recountMutualEdges() {
        int[] counts = new int[typeCounts.length];
        int total = 0;
        // A loaded view can have stale bits when the saved store had free ids
        int maxStoreId = graphStore.edgeStore.maxStoreId();
        for (int i = edgeBitVector.nextSetBit(0); i >= 0 && i < maxStoreId; i = edgeBitVector.nextSetBit(i + 1)) {
            EdgeImpl edge = getEdge(i);
            if (edge != null && edge.type < counts.length && edge.storeId < edge.mutualId && containsMutual(edge)) {
                counts[edge.type]++;
                total++;
            }
        }
        mutualEdgeTypeCounts = counts;
        mutualEdgesCount = total;
    }

    public int getNodeCount() {
        if (nodeView) {
            return nodeCount;
        }
        return graphStore.nodeStore.size();
    }

    public int getEdgeCount() {
        return edgeCount;
    }

    public int getUndirectedEdgeCount() {
        return undirectedEdgeCount;
    }

    public int getEdgeCount(int type) {
        EdgeTypeStore.checkValidId(type);
        int[] counts = typeCounts;
        return type < counts.length ? counts[type] : 0;
    }

    public int getUndirectedEdgeCount(int type) {
        EdgeTypeStore.checkValidId(type);
        int[] counts = undirectedTypeCounts;
        return type < counts.length ? counts[type] : 0;
    }

    @Override
    public GraphModelImpl getGraphModel() {
        return graphStore.graphModel;
    }

    @Override
    public boolean isMainView() {
        return false;
    }

    @Override
    public boolean isNodeView() {
        return nodeView;
    }

    @Override
    public boolean isEdgeView() {
        return edgeView;
    }

    public void setTimeInterval(Interval interval) {
        if (interval == null) {
            interval = Interval.INFINITY_INTERVAL;
        }
        this.interval = interval;
    }

    @Override
    public Interval getTimeInterval() {
        return interval;
    }

    @Override
    public boolean isDestroyed() {
        return storeId == GraphViewStore.NULL_VIEW;
    }

    protected int getVersion() {
        return Objects.hash(version.nodeVersion, version.edgeVersion);
    }

    protected GraphObserverImpl createGraphObserver(Graph graph, boolean withDiff) {
        if (observers != null) {
            // Constructed outside the monitor: the constructor takes the graph read lock and
            // acquiring it under the monitor would invert the lock order used elsewhere
            GraphObserverImpl observer = new GraphObserverImpl(graphStore, version, graph, withDiff);
            // The list also has its own monitor, so it stays safe even if auto-locking is disabled
            synchronized (observers) {
                observers.add(observer);
            }

            return observer;
        }
        return null;
    }

    protected void destroyGraphObserver(GraphObserverImpl observer) {
        if (observers != null) {
            synchronized (observers) {
                observers.remove(observer);
                observer.destroyObserver();
            }
        }
    }

    protected void destroyAllObservers() {
        if (observers != null) {
            synchronized (observers) {
                for (GraphObserverImpl graphObserverImpl : observers) {
                    graphObserverImpl.destroyObserver();
                }
                observers.clear();
            }
        }
    }

    protected void setEdgeType(EdgeImpl edgeImpl, int oldType, EdgeImpl oldMutual) {
        // The edge moves among its parallel edges
        edgeStamp++;
        ensureTypeCountArrayCapacity(edgeImpl.type);
        typeCounts[oldType]--;
        typeCounts[edgeImpl.type]++;

        if (oldMutual != null && containsEdge(oldMutual)) {
            // The old mutual edge may be paired again with another edge of the view, which replaces the old pair
            if (containsMutual(oldMutual)) {
                incrementEdgeVersion();
            } else {
                mutualEdgeTypeCounts[oldType]--;
                mutualEdgesCount--;
            }
        }
        if (containsMutual(edgeImpl)) {
            mutualEdgeTypeCounts[edgeImpl.type]++;
            mutualEdgesCount++;
        }
        updateUndirectedEdgeCount(oldType);
        updateUndirectedEdgeCount(edgeImpl.type);
    }

    // Called when the store pairs two existing edges
    protected void addMutualPair(EdgeImpl edgeImpl, EdgeImpl mutual) {
        if (containsEdge(edgeImpl) && containsEdge(mutual)) {
            incrementEdgeVersion();
            mutualEdgeTypeCounts[edgeImpl.type]++;
            mutualEdgesCount++;
            updateUndirectedEdgeCount(edgeImpl.type);
        }
    }

    // Whether the view contains the edge paired with the given edge
    boolean containsMutual(EdgeImpl edgeImpl) {
        return edgeImpl.mutualId != EdgeStore.NULL_ID && edgeBitVector.get(edgeImpl.mutualId);
    }

    // Count and index of the edge among the view's edges in its group, as count << 32 | index
    long getParallelEdge(EdgeImpl edgeImpl) {
        // An edge alone in the main graph is alone in the view
        if (edgeImpl.parallelCount > 1) {
            ParallelEdges snapshot = parallelEdges;
            if (snapshot == null || snapshot.stamp != edgeStamp) {
                snapshot = buildParallelEdges();
            }
            int[] values = snapshot.values;
            int i = 2 * edgeImpl.storeId;
            if (i >= 0 && i < values.length && values[i] != 0) {
                return (long) values[i] << 32 | values[i + 1];
            }
        }
        return 1L << 32;
    }

    // The caller may hold the read lock on another thread, so it's taken ahead of queued writers
    private ParallelEdges buildParallelEdges() {
        graphStore.autoReadLockBarging();
        try {
            synchronized (parallelEdgesMonitor) {
                ParallelEdges snapshot = parallelEdges;
                int stamp = edgeStamp;
                if (snapshot == null || snapshot.stamp != stamp) {
                    snapshot = new ParallelEdges(stamp, graphStore.edgeStore.buildParallelEdges(this));
                    parallelEdges = snapshot;
                }
                return snapshot;
            }
        } finally {
            graphStore.autoReadUnlock();
        }
    }

    private void addEdge(EdgeImpl edgeImpl) {
        incrementEdgeVersion();

        edgeBitVector.set(edgeImpl.storeId);
        edgeCount++;

        int type = edgeImpl.type;
        ensureTypeCountArrayCapacity(type);

        typeCounts[type]++;

        if (containsMutual(edgeImpl)) {
            mutualEdgeTypeCounts[type]++;
            mutualEdgesCount++;
        }
        updateUndirectedEdgeCount(type);

        IndexStore<Edge> indexStore = graphStore.edgeTable.store.indexStore;
        if (indexStore != null) {
            indexStore.indexInView(edgeImpl, this);
        }
        TimeIndexStore timeIndexStore = graphStore.timeStore.edgeIndexStore;
        if (timeIndexStore != null) {
            timeIndexStore.indexInView(edgeImpl, this);
        }
    }

    private void removeEdge(EdgeImpl edgeImpl) {
        incrementEdgeVersion();

        edgeBitVector.clear(edgeImpl.storeId);
        edgeCount--;
        typeCounts[edgeImpl.type]--;

        if (containsMutual(edgeImpl)) {
            mutualEdgeTypeCounts[edgeImpl.type]--;
            mutualEdgesCount--;
        }
        updateUndirectedEdgeCount(edgeImpl.type);

        IndexStore<Edge> indexStore = graphStore.edgeTable.store.indexStore;
        if (indexStore != null) {
            indexStore.clearInView(edgeImpl, this);
        }
        TimeIndexStore timeIndexStore = graphStore.timeStore.edgeIndexStore;
        if (timeIndexStore != null) {
            timeIndexStore.clearInView(edgeImpl, this);
        }
    }

    private NodeImpl getNode(int id) {
        return graphStore.nodeStore.get(id);
    }

    private EdgeImpl getEdge(int id) {
        return graphStore.edgeStore.get(id);
    }

    private void ensureTypeCountArrayCapacity(int type) {
        if (type >= typeCounts.length) {
            int[] newArray = new int[type + 1];
            System.arraycopy(typeCounts, 0, newArray, 0, typeCounts.length);
            typeCounts = newArray;

            int[] newMutualArray = new int[type + 1];
            System.arraycopy(mutualEdgeTypeCounts, 0, newMutualArray, 0, mutualEdgeTypeCounts.length);
            mutualEdgeTypeCounts = newMutualArray;
        }
        if (type >= undirectedTypeCounts.length) {
            int[] newUndirectedArray = new int[type + 1];
            System.arraycopy(undirectedTypeCounts, 0, newUndirectedArray, 0, undirectedTypeCounts.length);
            undirectedTypeCounts = newUndirectedArray;
        }
    }

    // Called once edgeCount, mutualEdgesCount and the type's counts are up to date
    private void updateUndirectedEdgeCount(int type) {
        undirectedEdgeCount = edgeCount - mutualEdgesCount;
        undirectedTypeCounts[type] = typeCounts[type] - mutualEdgeTypeCounts[type];
    }

    // Rebuilds all the undirected counts, after a bulk change
    protected void updateUndirectedEdgeCounts() {
        int[] counts = typeCounts;
        int[] undirected = new int[counts.length];
        for (int i = 0; i < counts.length; i++) {
            undirected[i] = counts[i] - (i < mutualEdgeTypeCounts.length ? mutualEdgeTypeCounts[i] : 0);
        }
        undirectedTypeCounts = undirected;
        undirectedEdgeCount = edgeCount - mutualEdgesCount;
    }

    public int deepHashCode() {
        int hash = 5;
        hash = 17 * hash + (this.nodeView ? 1 : 0);
        hash = 17 * hash + (this.edgeView ? 1 : 0);
        hash = 11 * hash + (this.nodeBitVector != null ? this.nodeBitVector.hashCode() : 0);
        hash = 11 * hash + (this.edgeBitVector != null ? this.edgeBitVector.hashCode() : 0);
        hash = 11 * hash + this.nodeCount;
        hash = 11 * hash + this.edgeCount;
        hash = 11 * hash + Arrays.hashCode(this.typeCounts);
        hash = 11 * hash + Arrays.hashCode(this.mutualEdgeTypeCounts);
        hash = 11 * hash + this.mutualEdgesCount;
        hash = 11 * hash + (this.interval != null ? this.interval.hashCode() : 0);
        return hash;
    }

    public boolean deepEquals(GraphViewImpl obj) {
        if (obj == null) {
            return false;
        }
        if (this.nodeBitVector != obj.nodeBitVector && (this.nodeBitVector == null || !this.nodeBitVector
                .equals(obj.nodeBitVector))) {
            return false;
        }
        if (this.edgeBitVector != obj.edgeBitVector && (this.edgeBitVector == null || !this.edgeBitVector
                .equals(obj.edgeBitVector))) {
            return false;
        }
        if (this.nodeCount != obj.nodeCount) {
            return false;
        }
        if (this.edgeCount != obj.edgeCount) {
            return false;
        }
        if (this.nodeView != obj.nodeView) {
            return false;
        }
        if (this.edgeView != obj.edgeView) {
            return false;
        }
        if (!Arrays.equals(this.typeCounts, obj.typeCounts)) {
            return false;
        }
        if (!Arrays.equals(this.mutualEdgeTypeCounts, obj.mutualEdgeTypeCounts)) {
            return false;
        }
        if (this.mutualEdgesCount != obj.mutualEdgesCount) {
            return false;
        }
        if (this.interval != obj.interval && (this.interval == null || !this.interval.equals(obj.interval))) {
            return false;
        }
        return true;
    }

    int incrementNodeVersion() {
        if (version != null) {
            return version.incrementAndGetNodeVersion();
        }
        return 0;
    }

    private int incrementEdgeVersion() {
        edgeStamp++;
        if (version != null) {
            return version.incrementAndGetEdgeVersion();
        }
        return 0;
    }

    private void checkNodeView() {
        if (!nodeView) {
            throw new RuntimeException("This method should only be used on a view with nodes enabled");
        }
    }

    private void checkEdgeView() {
        if (!edgeView) {
            throw new RuntimeException("This method should only be used on a view with edges enabled");
        }
    }

    private void checkIncidentNodesExists(final EdgeImpl e) {
        if (nodeView) {
            if (!nodeBitVector.get(e.source.storeId) || !nodeBitVector.get(e.target.storeId)) {
                throw new RuntimeException("Both source and target nodes need to be in the view");
            }
        }
    }

    private void checkValidEdgeObject(final Edge n) {
        if (n == null) {
            throw new NullPointerException();
        }
        if (!(n instanceof EdgeImpl)) {
            throw new ClassCastException("Object must be a EdgeImpl object");
        }
        if (((EdgeImpl) n).storeId == EdgeStore.NULL_ID) {
            throw new IllegalArgumentException("Edge should belong to a store");
        }
    }

    private void checkValidNodeObject(final Node n) {
        if (n == null) {
            throw new NullPointerException();
        }
        if (!(n instanceof NodeImpl)) {
            throw new ClassCastException("Object must be a NodeImpl object");
        }
        if (n.getStoreId() == NodeStore.NULL_ID) {
            throw new IllegalArgumentException("Node should belong to a store");
        }
    }

    // Values from EdgeStore.buildParallelEdges, for the given edge stamp
    static final class ParallelEdges {

        private final int stamp;
        private final int[] values;

        private ParallelEdges(int stamp, int[] values) {
            this.stamp = stamp;
            this.values = values;
        }
    }
}
