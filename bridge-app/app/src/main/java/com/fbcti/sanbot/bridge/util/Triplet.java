/**
 * @file        Triplet.java
 * @brief       Implements Triplet class.
 */
package com.fbcti.sanbot.bridge.util;

import android.support.annotation.Nullable;

/**
 * Stores a triplet of values of arbitrary type.
 *
 * All values are final.
 *
 * @version     1.1.001
 * @date        5 Dec 2026
 * @author      Ferry Blaazer
 * @copyright   2026 FBCTI
 * @since       1.1.001
 * @changelog
 * - NEW: initial version (1.1.001)
 */
public class Triplet<T1, T2, T3>
{
    /** First item in triplet. */
    private final T1 item1;

    /** Second item in triplet. */
    private final T2 item2;

    /** Third item in triplet. */
    private final T3 item3;

    /**
     * Creates a new triplet from the specified items.
     *
     * @param   item1       first item in triplet
     * @param   item2       second item in triplet
     * @param   item3       third item in triplet
     */
    public Triplet(T1 item1, T2 item2, T3 item3)
    {
        this.item1 = item1;
        this.item2 = item2;
        this.item3 = item3;
    }

    /**
     * Creates a shallow copy of the specified triplet.
     *
     * @param   triplet     triplet to copy
     */
    public Triplet(Triplet triplet)
    {
        if (triplet == null) throw new IllegalArgumentException("a source triplet must be specified");

        this.item1 = (T1)triplet.getItem1();
        this.item2 = (T2)triplet.getItem2();
        this.item3 = (T3)triplet.getItem3();
    }

    /**
     * Returns the first item in the triplet.
     *
     * @return  first item in triplet
     */
    @Nullable
    public T1 getItem1() { return item1; }

    /**
     * Returns the second item in the triplet.
     *
     * @return  second item in triplet
     */
    @Nullable
    public T2 getItem2() { return item2; }

    /**
     * Returns the third item in the triplet.
     *
     * @return  third item in triplet
     */
    @Nullable
    public T3 getItem3() { return item3; }
}
