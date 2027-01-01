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

import static org.gephi.graph.impl.GraphStoreConfiguration.DEFAULT_DYNAMIC_EDGE_WEIGHT_WHEN_MISSING;
import static org.gephi.graph.impl.GraphStoreConfiguration.DEFAULT_EDGE_WEIGHT;

import java.awt.Color;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Map;
import org.gephi.graph.api.Column;
import org.gephi.graph.api.Edge;
import org.gephi.graph.api.EdgeProperties;
import org.gephi.graph.api.GraphView;
import org.gephi.graph.api.Interval;
import org.gephi.graph.api.Table;

public class EdgeImpl extends ElementImpl implements Edge {

    // Const
    protected static final byte DIRECTED_BYTE = 1;
    protected static final byte STATIC_WEIGHT_BYTE = 2;
    private static final VarHandle WEIGHT;

    static {
        try {
            WEIGHT = MethodHandles.lookup().findVarHandle(EdgeImpl.class, "weight", double.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    // Final Data
    protected final NodeImpl source;
    protected final NodeImpl target;
    // Edge type
    protected int type;
    // Pointers
    protected int storeId = EdgeStore.NULL_ID;
    protected int nextOutEdge = EdgeStore.NULL_ID;
    protected int nextInEdge = EdgeStore.NULL_ID;
    protected int previousOutEdge = EdgeStore.NULL_ID;
    protected int previousInEdge = EdgeStore.NULL_ID;
    // Store id of the edge in the other direction, of the same type, this edge is paired with
    protected int mutualId = EdgeStore.NULL_ID;
    // Parallel edges: count and index among the edges getEdges(source, target) returns on the main graph
    protected int parallelCount = 1;
    protected int parallelIndex;
    // Flags
    protected final byte flags;
    // Weight when it's static, a dynamic weight is in the attributes
    protected volatile double weight;
    // Props
    protected final EdgePropertiesImpl properties;

    public EdgeImpl(Object id, GraphStore graphStore, NodeImpl source, NodeImpl target, int type, double weight, boolean directed) {
        super(id, graphStore);
        checkIdType(id);
        this.source = source;
        this.target = target;
        this.type = type;
        this.properties = graphStore == null || graphStore.configuration.isEnableEdgeProperties()
                ? new EdgePropertiesImpl() : null;
        byte edgeFlags = directed ? DIRECTED_BYTE : 0;
        if (graphStore == null || graphStore.configuration.getEdgeWeightType().equals(Double.class)) {
            edgeFlags |= STATIC_WEIGHT_BYTE;
            this.weight = weight;
        }
        this.flags = edgeFlags;
    }

    public EdgeImpl(Object id, NodeImpl source, NodeImpl target, int type, double weight, boolean directed) {
        this(id, null, source, target, type, weight, directed);
    }

    @Override
    public NodeImpl getSource() {
        return source;
    }

    @Override
    public NodeImpl getTarget() {
        return target;
    }

    @Override
    public double getWeight() {
        if (hasStaticWeight()) {
            return weight;
        }
        return getWeight(graphStore.getView());
    }

    @Override
    public boolean hasDynamicWeight() {
        return !Double.class.equals(graphStore.configuration.getEdgeWeightType());
    }

    @Override
    public void setWeight(double weight, double timestamp) {
        checkWeightDynamicType();
        setAttribute(graphStore.defaultColumns.edgeWeight(), weight, timestamp);
    }

    @Override
    public void setWeight(double weight, Interval interval) {
        checkWeightDynamicType();
        setAttribute(graphStore.defaultColumns.edgeWeight(), weight, interval);
    }

    @Override
    public double getWeight(double timestamp) {
        Column column = getColumnStore().getColumnByIndex(GraphStoreConfiguration.EDGE_WEIGHT_INDEX);
        checkStaticWeight(column);
        Double doubleVal = (Double) attributes.getAttribute(column, timestamp, null);
        return doubleVal != null ? doubleVal : DEFAULT_DYNAMIC_EDGE_WEIGHT_WHEN_MISSING;
    }

    @Override
    public double getWeight(Interval interval) {
        Column column = getColumnStore().getColumnByIndex(GraphStoreConfiguration.EDGE_WEIGHT_INDEX);
        checkStaticWeight(column);
        Double doubleVal = (Double) attributes.getAttribute(column, interval, getEstimator(column));
        return doubleVal != null ? doubleVal : DEFAULT_DYNAMIC_EDGE_WEIGHT_WHEN_MISSING;
    }

    @Override
    public double getWeight(GraphView view) {
        checkViewExist(view);
        if (hasStaticWeight()) {
            return weight;
        }
        return getWeight(view.getTimeInterval());
    }

    @Override
    public Iterable<Map.Entry> getWeights() {
        Column column = getColumnStore().getColumnByIndex(GraphStoreConfiguration.EDGE_WEIGHT_INDEX);
        checkStaticWeight(column);
        return attributes.getAttributes(column);
    }

    @Override
    public int getType() {
        return type;
    }

    @Override
    public void setType(int type) {
        graphStore.autoWriteLock();
        try {
            graphStore.edgeStore.setEdgeType(this, type);
        } finally {
            graphStore.autoWriteUnlock();
        }
    }

    @Override
    public Object getTypeLabel() {
        graphStore.autoReadLock();
        try {
            return graphStore.edgeTypeStore.getLabel(type);
        } finally {
            graphStore.autoReadUnlock();
        }
    }

    @Override
    public void setWeight(double weight) {
        checkWeightStaticType();

        Column column = getColumnStore().getColumnByIndex(GraphStoreConfiguration.EDGE_WEIGHT_INDEX);
        setAttribute(column, weight);
    }

    @Override
    public Object getAttribute(Column column) {
        if (isStaticWeight(column)) {
            checkColumn(column);
            return weight;
        }
        return super.getAttribute(column);
    }

    // A null value sets the default weight
    @Override
    public void setAttribute(Column column, Object value) {
        if (isStaticWeight(column)) {
            checkColumn(column);
            checkType(column, value);
            setStaticWeight(column, value != null ? (Double) value : DEFAULT_EDGE_WEIGHT);
        } else {
            super.setAttribute(column, value);
        }
    }

    // Sets the default weight
    @Override
    public Object removeAttribute(Column column) {
        if (isStaticWeight(column)) {
            checkColumn(column);
            return setStaticWeight(column, DEFAULT_EDGE_WEIGHT);
        }
        return super.removeAttribute(column);
    }

    @Override
    public Object[] getAttributes() {
        Object[] values = attributes.getBackingArray();
        if (hasStaticWeight() && values.length > GraphStoreConfiguration.EDGE_WEIGHT_INDEX) {
            values = values.clone();
            values[GraphStoreConfiguration.EDGE_WEIGHT_INDEX] = weight;
        }
        return values;
    }

    // Used by serialization, moves the static weight from the array to the field
    protected void setAttributesBackingArray(Object[] values) {
        if (hasStaticWeight() && values.length > GraphStoreConfiguration.EDGE_WEIGHT_INDEX) {
            if (values[GraphStoreConfiguration.EDGE_WEIGHT_INDEX] instanceof Double) {
                weight = (Double) values[GraphStoreConfiguration.EDGE_WEIGHT_INDEX];
            }
            values[GraphStoreConfiguration.EDGE_WEIGHT_INDEX] = null;
        }
        attributes.setBackingArray(values);
    }

    private Double setStaticWeight(Column column, double value) {
        Double oldValue = (double) WEIGHT.getAndSet(this, value);
        updateIndex(column, oldValue, value);
        return oldValue;
    }

    private boolean hasStaticWeight() {
        return (flags & STATIC_WEIGHT_BYTE) != 0;
    }

    // Compares the column itself, another column can take the weight's index once the weight column is removed
    private boolean isStaticWeight(Column column) {
        if (!hasStaticWeight() || column.getIndex() != GraphStoreConfiguration.EDGE_WEIGHT_INDEX) {
            return false;
        }
        return graphStore == null || column == graphStore.defaultColumns.edgeWeightColumn;
    }

    public int getNextOutEdge() {
        return nextOutEdge;
    }

    public int getNextInEdge() {
        return nextInEdge;
    }

    public int getPreviousOutEdge() {
        return previousOutEdge;
    }

    public int getPreviousInEdge() {
        return previousInEdge;
    }

    @Override
    public int getStoreId() {
        return storeId;
    }

    public void setStoreId(int id) {
        this.storeId = id;
    }

    public long getLongId() {
        return EdgeStore.getLongId(source, target, isDirected());
    }

    @Override
    public boolean isDirected() {
        return (flags & DIRECTED_BYTE) == 1;
    }

    @Override
    public boolean isMutual() {
        return mutualId != EdgeStore.NULL_ID;
    }

    @Override
    public boolean isSelfLoop() {
        return source == target;
    }

    @Override
    public Table getTable() {
        if (graphStore != null) {
            return graphStore.edgeTable;
        }
        return null;
    }

    @Override
    ColumnStore getColumnStore() {
        if (graphStore != null) {
            return graphStore.edgeTable.store;
        }
        return null;
    }

    @Override
    DefaultColumnsImpl.TableDefaultColumns getDefaultColumns() {
        if (graphStore != null) {
            return graphStore.defaultColumns.edgeDefaultColumns;
        }
        return null;
    }

    @Override
    TimeIndexStore getTimeIndexStore() {
        if (graphStore != null) {
            return graphStore.timeStore.edgeIndexStore;
        }
        return null;
    }

    @Override
    boolean isValid() {
        return storeId != EdgeStore.NULL_ID;
    }

    @Override
    public float r() {
        return properties.r();
    }

    @Override
    public float g() {
        return properties.g();
    }

    @Override
    public float b() {
        return properties.b();
    }

    @Override
    public float alpha() {
        return properties.alpha();
    }

    @Override
    public TextPropertiesImpl getTextProperties() {
        return properties.getTextProperties();
    }

    protected void setEdgeProperties(EdgePropertiesImpl edgeProperties) {
        properties.rgba = edgeProperties.rgba;
        if (properties.textProperties != null) {
            properties.setTextProperties(edgeProperties.textProperties);
        }
    }

    @Override
    public int getRGBA() {
        return properties.rgba;
    }

    @Override
    public Color getColor() {
        return properties.getColor();
    }

    @Override
    public void setR(float r) {
        properties.setR(r);
    }

    @Override
    public void setG(float g) {
        properties.setG(g);
    }

    @Override
    public void setB(float b) {
        properties.setB(b);
    }

    @Override
    public void setAlpha(float a) {
        properties.setAlpha(a);
    }

    @Override
    public void setColor(Color color) {
        properties.setColor(color);
    }

    final void checkIdType(Object id) {
        if (graphStore != null && !id.getClass().equals(graphStore.configuration.getEdgeIdType())) {
            throw new IllegalArgumentException(
                    "The id class does not match with the expected type (" + graphStore.configuration.getEdgeIdType()
                            .getName() + ")");
        }
    }

    final void checkWeightStaticType() {
        if (graphStore != null && !Double.class.equals(graphStore.configuration.getEdgeWeightType())) {
            throw new IllegalArgumentException(
                    "The weight class does not match with the expected type (" + graphStore.configuration
                            .getEdgeWeightType().getName() + ")");
        }
    }

    final void checkWeightDynamicType() {
        if (graphStore != null && Double.class.equals(graphStore.configuration.getEdgeWeightType())) {
            throw new IllegalArgumentException(
                    "The weight class does not match with the expected type (" + graphStore.configuration
                            .getEdgeWeightType().getName() + ")");
        }
    }

    final void checkStaticWeight(Column column) {
        if (!column.isDynamicAttribute()) {
            throw new IllegalStateException("The weight is static, call getWeight() instead");
        }
    }

    protected static class EdgePropertiesImpl implements EdgeProperties {

        protected final TextPropertiesImpl textProperties;
        protected int rgba;

        public EdgePropertiesImpl() {
            textProperties = new TextPropertiesImpl();
            this.rgba = 255 << 24; // Alpha set to 1
        }

        @Override
        public float r() {
            return ((rgba >> 16) & 0xFF) / 255f;
        }

        @Override
        public float g() {
            return ((rgba >> 8) & 0xFF) / 255f;
        }

        @Override
        public float b() {
            return (rgba & 0xFF) / 255f;
        }

        @Override
        public float alpha() {
            return ((rgba >> 24) & 0xFF) / 255f;
        }

        @Override
        public int getRGBA() {
            return rgba;
        }

        @Override
        public TextPropertiesImpl getTextProperties() {
            return textProperties;
        }

        protected void setTextProperties(TextPropertiesImpl textProperties) {
            this.textProperties.rgba = textProperties.rgba;
            this.textProperties.size = textProperties.size;
            this.textProperties.text = textProperties.text;
            this.textProperties.visible = textProperties.visible;
        }

        @Override
        public Color getColor() {
            return new Color(rgba, true);
        }

        @Override
        public void setR(float r) {
            rgba = (rgba & 0xFF00FFFF) | (((int) (r * 255f)) << 16);
        }

        @Override
        public void setG(float g) {
            rgba = (rgba & 0xFFFF00FF) | ((int) (g * 255f)) << 8;
        }

        @Override
        public void setB(float b) {
            rgba = (rgba & 0xFFFFFF00) | ((int) (b * 255f));
        }

        @Override
        public void setAlpha(float a) {
            rgba = (rgba & 0xFFFFFF) | ((int) (a * 255f)) << 24;
        }

        @Override
        public void setColor(Color color) {
            rgba = (color.getAlpha() << 24) | color.getRGB();
        }

        public int deepHashCode() {
            int hash = 3;
            hash = 29 * hash + this.rgba;
            hash = 29 * hash + (this.textProperties != null ? this.textProperties.deepHashCode() : 0);
            return hash;
        }

        public boolean deepEquals(EdgePropertiesImpl obj) {
            if (obj == null) {
                return false;
            }
            if (this.rgba != obj.rgba) {
                return false;
            }
            if (this.textProperties != obj.textProperties && (this.textProperties == null || !this.textProperties
                    .deepEquals(obj.textProperties))) {
                return false;
            }
            return true;
        }
    }
}
