package au.org.ala.spatial.util

import org.locationtech.jts.io.WKTReader
import spock.lang.Specification
import spock.lang.Unroll
import org.geotools.data.DefaultTransaction
import org.geotools.data.Transaction
import org.geotools.data.shapefile.ShapefileDataStore
import org.geotools.data.shapefile.ShapefileDataStoreFactory
import org.geotools.data.simple.SimpleFeatureStore
import org.geotools.feature.DefaultFeatureCollection
import org.geotools.feature.simple.SimpleFeatureBuilder
import org.geotools.feature.simple.SimpleFeatureTypeBuilder
import org.geotools.geometry.jts.JTS
import org.geotools.referencing.CRS
import org.geotools.referencing.crs.DefaultGeographicCRS
import org.locationtech.jts.algorithm.distance.DiscreteHausdorffDistance
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.Polygon
import org.opengis.feature.simple.SimpleFeatureType
import org.opengis.referencing.crs.CoordinateReferenceSystem
import spock.lang.TempDir

class SpatialUtilsSpec extends Specification {

    // Spherical area of a 1x1 degree cell on the equator: R^2 * dLng * sin(1 degree), in sq km
    static final double EQUATOR_CELL_SQ_KM = 6378137d * 6378137d * Math.toRadians(1) * Math.sin(Math.toRadians(1)) / 1e6

    @Unroll
    void "longitude #lng survives a round trip through pixels"() {
        expect:
        Math.abs(SpatialUtils.convertPixelToLng(SpatialUtils.convertLngToPixel(lng)) - lng) < 1e-5

        where:
        lng << [-180d, -3.7d, 0d, 151.2d, 179.9d]
    }

    @Unroll
    void "latitude #lat survives a round trip through pixels"() {
        expect:
        Math.abs(SpatialUtils.convertPixelToLat(SpatialUtils.convertLatToPixel(lat)) - lat) < 1e-5

        where:
        lat << [-85d, -35.3d, 0d, 40.4d, 85d]
    }

    void "the origin maps to the centre of the pixel space"() {
        expect:
        SpatialUtils.convertLngToPixel(0) == 268435456
        SpatialUtils.convertLatToPixel(0) == 268435456
    }

    @Unroll
    void "#meters metres survive a round trip through web mercator"() {
        expect:
        Math.abs(SpatialUtils.convertLngToMeters(SpatialUtils.convertMetersToLng(meters)) - meters) < 1e-6
        Math.abs(SpatialUtils.convertLatToMeters(SpatialUtils.convertMetersToLat(meters)) - meters) < 1e-3

        where:
        meters << [-1000000d, 0d, 12345.6d, 5000000d]
    }

    void "the edge of the web mercator world is longitude 180"() {
        expect:
        Math.abs(SpatialUtils.convertMetersToLng(20037508.342789244) - 180) < 1e-9
    }

    void "metres and pixels conversions are inverse"() {
        when:
        double pixels = SpatialUtils.convertMetersToPixels(1000, 40, 10)

        then:
        Math.abs(SpatialUtils.convertPixelsToMeters(1, 40, 10) * pixels - 1000) < 1e-6
    }

    @Unroll
    void "planeDistance of one degree on the equator at zoom #zoom is #expected pixels"() {
        expect:
        SpatialUtils.planeDistance(0, 0, 0, 1, zoom) == expected

        where:
        zoom | expected
        21   | 1491308
        10   | 728
        0    | 0
    }

    void "convertGeoToPoints turns polygon WKT into colon separated pairs"() {
        expect:
        SpatialUtils.convertGeoToPoints('POLYGON((1 2,3 4,5 6,1 2))') == '1:2,3:4,5:6,1:2'
        SpatialUtils.convertGeoToPoints('MULTIPOLYGON(((1 2,3 4,5 6,1 2)),((7 8,9 10,11 12,7 8)))') ==
                '1:2,3:4,5:6,1:2S7:8,9:10,11:12,7:8'
        SpatialUtils.convertGeoToPoints(null) == ''
    }

    void "calculateArea of a coordinate array returns sq km"() {
        given:
        double[][] cell = [[0, 0], [0, 1], [1, 1], [1, 0], [0, 0]] as double[][]

        expect:
        Math.abs(SpatialUtils.calculateArea(cell) - EQUATOR_CELL_SQ_KM) / EQUATOR_CELL_SQ_KM < 0.001
    }

    void "calculateArea of WKT returns sq m and does not depend on ring direction"() {
        given:
        double expected = EQUATOR_CELL_SQ_KM * 1e6

        expect:
        Math.abs(SpatialUtils.calculateArea('POLYGON((0 0,0 1,1 1,1 0,0 0))') - expected) / expected < 0.001
        Math.abs(SpatialUtils.calculateArea('POLYGON((0 0,1 0,1 1,0 1,0 0))') - expected) / expected < 0.001
    }

    void "calculateArea sums the polygons of a MULTIPOLYGON"() {
        given:
        double single = SpatialUtils.calculateArea('POLYGON((0 0,0 1,1 1,1 0,0 0))')

        when:
        double multi = SpatialUtils.calculateArea('MULTIPOLYGON(((0 0,0 1,1 1,1 0,0 0)),((0 -1,0 0,1 0,1 -1,0 -1)))')

        then:
        Math.abs(multi - 2 * single) / single < 0.001
    }

    // JTS writes the parts of a MULTIPOLYGON separated by ", " (Geometry.toText()), and that is the
    // form AooEoo, FieldCreation, GridClassBuilder and the area report pass to calculateArea.
    void "calculateArea sums the polygons of a MULTIPOLYGON written by JTS"() {
        given:
        double single = SpatialUtils.calculateArea('POLYGON((0 0,0 1,1 1,1 0,0 0))')
        String jts = new WKTReader()
                .read('MULTIPOLYGON(((0 0,0 1,1 1,1 0,0 0)),((0 -1,0 0,1 0,1 -1,0 -1)))')
                .toText()

        expect:
        jts.contains(')), ((')

        and:
        Math.abs(SpatialUtils.calculateArea(jts) - 2 * single) / single < 0.001
    }

    // Areas uploaded through /shape/upload/wkt are normalised by JTS first, so the rings of a polygon
    // reach calculateArea separated by "), (" and its parts by ")), ((".
    void "calculateArea separates the rings of a polygon written by JTS"() {
        given:
        double shell = SpatialUtils.calculateArea('POLYGON((0 0,0 2,2 2,2 0,0 0))')
        double hole = SpatialUtils.calculateArea('POLYGON((0.5 0.5,0.5 1.5,1.5 1.5,1.5 0.5,0.5 0.5))')
        String jts = new WKTReader()
                .read('POLYGON((0 0,0 2,2 2,2 0,0 0),(0.5 0.5,1.5 0.5,1.5 1.5,0.5 1.5,0.5 0.5))')
                .toText()

        expect:
        jts.contains('), (')

        and:
        Math.abs(SpatialUtils.calculateArea(jts) - (shell - hole)) / (shell - hole) < 0.001
    }

    @Unroll
    void "calculateArea subtracts a hole drawn #direction the shell"() {
        given:
        double shell = SpatialUtils.calculateArea('POLYGON((0 0,0 2,2 2,2 0,0 0))')
        double hole = SpatialUtils.calculateArea('POLYGON((0.5 0.5,0.5 1.5,1.5 1.5,1.5 0.5,0.5 0.5))')

        expect:
        Math.abs(SpatialUtils.calculateArea(wkt) - (shell - hole)) / (shell - hole) < 0.001

        where:
        direction               | wkt
        // WKT does not mandate a ring orientation, so a hole may run either way
        'the opposite way from' | 'POLYGON((0 0,0 2,2 2,2 0,0 0),(0.5 0.5,1.5 0.5,1.5 1.5,0.5 1.5,0.5 0.5))'
        'the same way as'       | 'POLYGON((0 0,0 2,2 2,2 0,0 0),(0.5 0.5,0.5 1.5,1.5 1.5,1.5 0.5,0.5 0.5))'
    }

    void "calculateArea recognises the whole world"() {
        expect:
        SpatialUtils.calculateArea('POLYGON((-180 -90,-180 90,180 90,180 -90,-180 -90))') == 510000000000000d
    }

    void "cells get smaller towards the poles"() {
        expect:
        SpatialUtils.cellArea(1, 0) > SpatialUtils.cellArea(1, 30)
        SpatialUtils.cellArea(1, 30) > SpatialUtils.cellArea(1, 60)
        Math.abs(SpatialUtils.cellArea(1, 0) - EQUATOR_CELL_SQ_KM) / EQUATOR_CELL_SQ_KM < 0.001
    }

    void "cellArea is symmetric around the equator"() {
        expect:
        SpatialUtils.cellArea(1, 45.5) == SpatialUtils.cellArea(1, -45.5)
    }

    static double areaOfCellAt(double resolution, double latitude) {
        double miny = Math.floor(latitude / resolution) * resolution
        double[][] cell = [[0, miny], [0, miny + resolution], [resolution, miny + resolution], [resolution, miny], [0, miny]] as double[][]
        SpatialUtils.calculateArea(cell)
    }

    void "cellArea with a resolution of 1 matches the area of that cell"() {
        given:
        double expected = areaOfCellAt(1, 40.4)

        expect:
        Math.abs(SpatialUtils.cellArea(1, 40.4) - expected) / expected < 0.001
    }

    @Unroll
    void "cellArea with resolution #resolution at latitude #latitude matches the area of that cell"() {
        given:
        double expected = areaOfCellAt(resolution, latitude)

        expect:
        Math.abs(SpatialUtils.cellArea(resolution, latitude) - expected) / expected < 0.001

        where:
        resolution | latitude
        0.5d       | 60.2d
        0.1d       | 35.05d
        2d         | 10.5d
    }

    static String kml(String body) {
        '<?xml version="1.0" encoding="UTF-8"?>\n<kml xmlns="http://www.opengis.net/kml/2.2">' + body + '</kml>'
    }

    static final String PLACEMARK = '<Placemark><name>a</name><Polygon><outerBoundaryIs><LinearRing><coordinates>' +
            '1,1 1,2 2,2 2,1 1,1</coordinates></LinearRing></outerBoundaryIs></Polygon></Placemark>'

    // A KML whose Placemark sits directly inside <kml>, as the ones the hub writes do, came back without geometry.
    @Unroll
    void "getKMLPolygonAsWKT reads a placemark #description"() {
        expect:
        SpatialUtils.getKMLPolygonAsWKT(kml(body)).startsWith('POLYGON')

        where:
        description         | body
        'at the root'       | PLACEMARK
        'inside a document' | '<Document>' + PLACEMARK + '</Document>'
        'inside a folder'   | '<Document><Folder>' + PLACEMARK + '</Folder></Document>'
    }

    // ---- from spatial-service-es-dev ----

    static final String KML_PLACEMARK = '''<Placemark><name>area</name><Polygon><outerBoundaryIs><LinearRing>
<coordinates>110,-40 110,-30 120,-30 120,-40 110,-40</coordinates>
</LinearRing></outerBoundaryIs></Polygon></Placemark>'''


    /** Pixels per degree of longitude for a 256 px tile world at the given zoom. */
    static double pxPerDegree(int zoom) {
        256 * Math.pow(2, zoom) / 360
    }

    @TempDir
    File tmp

    WKTReader reader = new WKTReader()

    // ---- pixel / metre conversions ----

    def "convertLngToPixel maps -180, 0 and 180 to the edges and the centre of the zoom 21 world"() {
        expect:
        SpatialUtils.convertLngToPixel(-180) == 0
        SpatialUtils.convertLngToPixel(0) == 268435456
        SpatialUtils.convertLngToPixel(180) == 2 * 268435456
        SpatialUtils.convertLatToPixel(0) == 268435456
    }

    @Unroll
    def "longitude #lng and latitude #lat survive a round trip through pixels"() {
        expect:
        Math.abs(SpatialUtils.convertPixelToLng(SpatialUtils.convertLngToPixel(lng)) - lng) < 1e-5
        Math.abs(SpatialUtils.convertPixelToLat(SpatialUtils.convertLatToPixel(lat)) - lat) < 1e-5

        where:
        lng    | lat
        0      | 0
        149.13 | -35.28
        -70.5  | 60.1
        179.9  | -84
    }

    def "convertLatToPixel increases to the south (screen coordinates)"() {
        expect:
        SpatialUtils.convertLatToPixel(-35) > SpatialUtils.convertLatToPixel(0)
        SpatialUtils.convertLatToPixel(35) < SpatialUtils.convertLatToPixel(0)
        SpatialUtils.convertLatToPixel(35) + SpatialUtils.convertLatToPixel(-35) == 2 * 268435456
    }

    @Unroll
    def "planeDistance between #lng1 and #lng2 on the equator at zoom #zoom is the pixel distance of a 256 px tile world"() {
        expect:
        SpatialUtils.planeDistance(0, lng1, 0, lng2, zoom) == (int) Math.floor(Math.abs(lng2 - lng1) * pxPerDegree(zoom))

        where:
        lng1 | lng2 | zoom
        0    | 1    | 10
        0    | 10   | 5
        -20  | 30   | 3
        100  | 101  | 21
    }

    def "convertMetersToPixels is the inverse of convertPixelsToMeters"() {
        expect:
        Math.abs(SpatialUtils.convertMetersToPixels(SpatialUtils.convertPixelsToMeters(37, -35, 9), -35, 9) - 37) < 1e-9
    }

    def "at zoom 0 one pixel on the equator is 156543.03 m"() {
        expect:
        Math.abs(SpatialUtils.convertPixelsToMeters(1, 0, 0) - 156543.03392) < 1e-3
        Math.abs(SpatialUtils.convertPixelsToMeters(1, 60, 0) - 156543.03392 / 2) < 1e-3
    }

    @Unroll
    def "lng/lat (#lng, #lat) <-> web mercator metres agrees with GeoTools EPSG:3857"() {
        given:
        def transform = CRS.findMathTransform(DefaultGeographicCRS.WGS84, CRS.decode('EPSG:3857', true), true)
        double[] expected = new double[2]
        transform.transform([lng, lat] as double[], 0, expected, 0, 1)

        expect:
        Math.abs(SpatialUtils.convertLngToMeters(lng) - expected[0]) < 0.01
        Math.abs(SpatialUtils.convertLatToMeters(lat) - expected[1]) < 0.01
        Math.abs(SpatialUtils.convertMetersToLng(expected[0]) - lng) < 1e-8
        Math.abs(SpatialUtils.convertMetersToLat(expected[1]) - lat) < 1e-8

        where:
        lng    | lat
        0      | 0
        149.13 | -35.28
        -120   | 45
        180    | 85
    }

    // ---- convertGeoToPoints ----

    def "convertGeoToPoints converts a POLYGON to 'lng:lat' pairs separated by commas"() {
        expect:
        SpatialUtils.convertGeoToPoints('POLYGON((1 2,3 4,5 6,1 2))') == '1:2,3:4,5:6,1:2'
    }

    def "convertGeoToPoints separates the polygons of a MULTIPOLYGON with 'S'"() {
        expect:
        SpatialUtils.convertGeoToPoints('MULTIPOLYGON(((1 2,3 4,5 6,1 2)),((7 8,9 10,11 12,7 8)))') == '1:2,3:4,5:6,1:2S7:8,9:10,11:12,7:8'
    }

    def "convertGeoToPoints returns an empty string for null"() {
        expect:
        SpatialUtils.convertGeoToPoints(null) == ''
    }
    static final String EXPECTED_KML_WKT = 'POLYGON((110 -40,110 -30,120 -30,120 -40,110 -40))'

    @Unroll
    def "getKMLPolygonAsWKT reads a polygon placemark #where"() {
        when:
        String wkt = SpatialUtils.getKMLPolygonAsWKT(kml(body))

        then:
        reader.read(wkt).equalsExact(reader.read(EXPECTED_KML_WKT))
        !wkt.contains(', ')
        !wkt.contains(' (')

        where:
        where                     | body
        'in a Document'           | "<Document>${KML_PLACEMARK}</Document>"
        'in a Folder'             | "<Folder>${KML_PLACEMARK}</Folder>"
        'in a Document/Folder'    | "<Document><Folder>${KML_PLACEMARK}</Folder></Document>"
    }

    /**
     * A kml element may hold a single Placemark without a Document or Folder. The parser then
     * returns the placemark itself, which has no "Feature" attribute, and
     * placemarks.isEmpty() throws a NullPointerException (the upload fails with "KML parsing failure").
     */
    def "getKMLPolygonAsWKT reads a polygon placemark that is not in a Document or Folder"() {
        expect:
        reader.read(SpatialUtils.getKMLPolygonAsWKT(kml(KML_PLACEMARK))).equalsExact(reader.read(EXPECTED_KML_WKT))
    }

    def "getKMLPolygonAsWKT returns an empty string when there is no geometry"() {
        expect:
        SpatialUtils.getKMLPolygonAsWKT(kml('<Document><name>empty</name><Placemark><name>no geometry</name></Placemark></Document>')) == ''
    }

    // ---- getShapeFileFeaturesAsWkt ----

    private File shapefileDir(String name, String wkt) {
        File dir = new File(tmp, name)
        dir.mkdirs()
        SpatialConversionUtils.saveShapefile(new File(dir, name + '.shp'), wkt, 'n', 'd')
        dir
    }

    static final String TWO_POLYGONS = 'GEOMETRYCOLLECTION(POLYGON((110 -40,110 -30,120 -30,120 -40,110 -40)),POLYGON((130 -40,130 -30,140 -30,140 -40,130 -40)))'

    def "getShapeFileFeaturesAsWkt('all') merges every feature"() {
        given:
        File dir = shapefileDir('all', TWO_POLYGONS)

        expect:
        reader.read(SpatialUtils.getShapeFileFeaturesAsWkt(dir, 'all')).equalsTopo(reader.read(TWO_POLYGONS).union())
    }

    def "getShapeFileFeaturesAsWkt with a list of indexes returns only those features"() {
        given:
        File dir = shapefileDir('some', TWO_POLYGONS)
        Geometry gc = reader.read(TWO_POLYGONS)

        when:
        Geometry first = reader.read(SpatialUtils.getShapeFileFeaturesAsWkt(dir, '0'))
        Geometry second = reader.read(SpatialUtils.getShapeFileFeaturesAsWkt(dir, '1'))
        Geometry both = reader.read(SpatialUtils.getShapeFileFeaturesAsWkt(dir, '0,1'))

        then:
        [first, second].every { it instanceof Polygon || it.numGeometries == 1 }
        // the shapefile does not have to keep the order of the GEOMETRYCOLLECTION
        (first.equalsTopo(gc.getGeometryN(0)) && second.equalsTopo(gc.getGeometryN(1))) ||
                (first.equalsTopo(gc.getGeometryN(1)) && second.equalsTopo(gc.getGeometryN(0)))
        both.equalsTopo(gc.union())
    }

    def "getShapeFileFeaturesAsWkt rejects a directory that does not exist"() {
        when:
        SpatialUtils.getShapeFileFeaturesAsWkt(new File(tmp, 'nope'), 'all')

        then:
        thrown(IllegalArgumentException)
    }

    /** Writes a polygon shapefile in the given CRS (with its .prj). */
    private File projectedShapefile(String name, CoordinateReferenceSystem crs, Geometry g) {
        File dir = new File(tmp, name)
        dir.mkdirs()
        File shp = new File(dir, name + '.shp')

        SimpleFeatureTypeBuilder b = new SimpleFeatureTypeBuilder()
        b.setName(name)
        b.setCRS(crs)
        b.add('the_geom', Polygon)
        SimpleFeatureType type = b.buildFeatureType()

        ShapefileDataStore ds = (ShapefileDataStore) new ShapefileDataStoreFactory().createNewDataStore([url: shp.toURI().toURL()])
        ds.createSchema(type)
        Transaction t = new DefaultTransaction('create')
        SimpleFeatureStore store = (SimpleFeatureStore) ds.getFeatureSource(ds.typeNames[0])
        store.transaction = t
        DefaultFeatureCollection c = new DefaultFeatureCollection()
        SimpleFeatureBuilder fb = new SimpleFeatureBuilder(type)
        fb.add(g)
        c.add(fb.buildFeature(null))
        store.addFeatures(c)
        t.commit()
        t.close()
        ds.dispose()
        dir
    }

    def "an uploaded shapefile in web mercator (EPSG:3857) is returned in longitude/latitude"() {
        given:
        Geometry lonLat = reader.read('POLYGON((149 -35,149 -34,150 -34,150 -35,149 -35))')
        CoordinateReferenceSystem mercator = CRS.decode('EPSG:3857', true)
        Geometry metres = JTS.transform(lonLat, CRS.findMathTransform(DefaultGeographicCRS.WGS84, mercator, true))
        File dir = projectedShapefile('merc', mercator, metres)

        when:
        Geometry all = reader.read(SpatialUtils.getShapeFileFeaturesAsWkt(dir, 'all'))
        Geometry one = reader.read(SpatialConversionUtils.getShapeFileFeatureAsWKT(dir, 0))

        then:
        DiscreteHausdorffDistance.distance(all, lonLat) < 1e-6
        DiscreteHausdorffDistance.distance(one, lonLat) < 1e-6
    }

    def "an ArcGIS Online export (WGS_1984_Web_Mercator_Auxiliary_Sphere .prj) is returned in longitude/latitude"() {
        given:
        Geometry lonLat = reader.read('POLYGON((149 -35,149 -34,150 -34,150 -35,149 -35))')
        CoordinateReferenceSystem mercator = CRS.decode('EPSG:3857', true)
        Geometry metres = JTS.transform(lonLat, CRS.findMathTransform(DefaultGeographicCRS.WGS84, mercator, true))
        File dir = projectedShapefile('arcgis', mercator, metres)
        new File(dir, 'arcgis.prj').text = 'PROJCS["WGS_1984_Web_Mercator_Auxiliary_Sphere",GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]],PROJECTION["Mercator_Auxiliary_Sphere"],PARAMETER["False_Easting",0.0],PARAMETER["False_Northing",0.0],PARAMETER["Central_Meridian",0.0],PARAMETER["Standard_Parallel_1",0.0],PARAMETER["Auxiliary_Sphere_Type",0.0],UNIT["Meter",1.0]]'

        when:
        Geometry all = reader.read(SpatialUtils.getShapeFileFeaturesAsWkt(dir, 'all'))
        Geometry one = reader.read(SpatialConversionUtils.getShapeFileFeatureAsWKT(dir, 0))

        then:
        DiscreteHausdorffDistance.distance(all, lonLat) < 1e-6
        DiscreteHausdorffDistance.distance(one, lonLat) < 1e-6
    }
}
