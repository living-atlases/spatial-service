package au.org.ala.spatial.intersect

import spock.lang.Specification
import spock.lang.Unroll

/**
 * The bounding box to grid cell rasterisation that GridCutterService and ComplexRegion use.
 *
 * getOverlapGridCells_Box clamped the start of each axis up from below the grid and the end down
 * from above it, but not the other way round, so a box that does not reach the grid left the start
 * beyond its end: outside on one axis that is a negative array length, and outside on both a
 * positive one holding that many cells left at 0,0.
 */
class SimpleRegionBoxGridSpec extends Specification {

    @Unroll
    void "getOverlapGridCells for a box outside the grid returns no cells (#points)"() {
        given:
        SimpleRegion r = SimpleRegion.parseSimpleRegion(points)

        expect:
        r.getType() == SimpleRegion.BOUNDING_BOX

        when:
        int[][] cells = r.getOverlapGridCells(0, 0, 1, 1, 10, 10, null)

        then:
        noExceptionThrown()
        cells.length == 0

        where:
        points << ['2 0.2,2 0.8,3 0.8,3 0.2,2 0.2',
                   '-3 0.2,-3 0.8,-2 0.8,-2 0.2,-3 0.2',
                   '0.2 2,0.2 3,0.8 3,0.8 2,0.2 2',
                   '0.2 -3,0.2 -2,0.8 -2,0.8 -3,0.2 -3',
                   '2 2,2 3,3 3,3 2,2 2',
                   '2 0.2,2 0.8,3 0.8,3 0.2']
    }

    /** The same box, with a three state map to fill, must not write outside the grid either. */
    void "getOverlapGridCells for a box outside the grid leaves the three state map untouched"() {
        given:
        SimpleRegion r = SimpleRegion.parseSimpleRegion('2 0.2,2 0.8,3 0.8,3 0.2,2 0.2')
        byte[][] map = new byte[10][10]

        when:
        int[][] cells = r.getOverlapGridCells(0, 0, 1, 1, 10, 10, map)

        then:
        noExceptionThrown()
        cells.length == 0
        map.every { byte[] row -> row.every { it == SimpleRegion.GI_UNDEFINED } }
    }

    /** Clamping both ends must leave a box that does reach the grid where it was. */
    void "getOverlapGridCells for a box inside the grid returns the cells it covers"() {
        given:
        SimpleRegion r = SimpleRegion.parseSimpleRegion('0.25 0.25,0.25 0.55,0.55 0.55,0.55 0.25,0.25 0.25')

        when:
        int[][] cells = r.getOverlapGridCells(0, 0, 1, 1, 10, 10, null)

        then:
        cells.collect { [it[0], it[1]] } as Set == [2, 3, 4, 5].collectMany { x -> [2, 3, 4, 5].collect { y -> [x, y] } } as Set
    }
}
