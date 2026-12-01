package au.org.ala.spatial.intersect

import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Path

class IniReaderSpec extends Specification {

    @TempDir
    Path tmp

    IniReader read(String content) {
        File f = tmp.resolve('test.ini').toFile()
        f.text = content
        new IniReader(f.path)
    }

    void "reads values by section and key"() {
        when:
        IniReader ini = read('''
# a comment
; another comment
[General]
Title=Annual mean temperature
Version=2
[Data]
MinValue=-12.5
Url=http://example.org/?a=b
''')

        then:
        ini.getStringValue('General', 'Title') == 'Annual mean temperature'
        ini.getIntegerValue('General', 'Version') == 2
        ini.getDoubleValue('Data', 'MinValue') == -12.5d
        ini.getStringValue('Data', 'Url') == 'http://example.org/?a=b'
        ini.valueExists('General', 'Title')
        !ini.valueExists('General', 'Missing')
    }

    void "missing or invalid values have defaults"() {
        when:
        IniReader ini = read('[General]\nTitle=abc\n')

        then:
        ini.getStringValue('General', 'Missing') == ''
        ini.getIntegerValue('General', 'Missing') == 0
        ini.getIntegerValue('General', 'Title') == 0
        ini.getDoubleValue('General', 'Title') == 0d
    }

    void "a missing file gives an empty document"() {
        when:
        IniReader ini = new IniReader(tmp.resolve('missing.ini').toString())

        then:
        !ini.valueExists('General', 'Title')
    }

    void "values survive a write and read round trip"() {
        given:
        IniReader ini = read('[General]\nTitle=abc\n')
        ini.setValue('Data', 'MaxValue', '42.5')
        String out = tmp.resolve('out.ini').toString()

        when:
        ini.write(out)
        IniReader copy = new IniReader(out)

        then:
        copy.getStringValue('General', 'Title') == 'abc'
        copy.getDoubleValue('Data', 'MaxValue') == 42.5d
    }

    // A section name and a key of one character were dropped by two off by one comparisons, so a layer whose
    // .grd header uses short names lost those values.
    void "a section name and a key of one character are read"() {
        when:
        IniReader ini = read('[D]\na=1\nbb=2\n')

        then:
        ini.getIntegerValue('D', 'a') == 1
        ini.getIntegerValue('D', 'bb') == 2
    }

    // ---- from spatial-service-es-dev ----


    @TempDir
    File tmpDir

    String write(String name, String text) {
        File f = new File(tmpDir, name)
        f.text = text
        f.path
    }

    static final String GRD = '''[General]
Title=bio01
; a comment
# another comment
[GeoReference]
Columns=4320
MinX=-180.0
MaxX=180
ResolutionX=0.08333333333333333
[Data]
DataType=FLT4BYTES
NoDataValue=-9999
Units=1/10 degC
Expression=a=b+c
'''

    def "values are read by section and key"() {
        when:
        IniReader ir = new IniReader(write('a.grd', GRD))

        then:
        ir.getStringValue('General', 'Title') == 'bio01'
        ir.getIntegerValue('GeoReference', 'Columns') == 4320
        ir.getDoubleValue('GeoReference', 'MinX') == -180d
        ir.getDoubleValue('GeoReference', 'ResolutionX') == 0.08333333333333333d
        ir.getDoubleValue('Data', 'NoDataValue') == -9999d
        ir.getStringValue('Data', 'Units') == '1/10 degC'
        ir.valueExists('Data', 'DataType')
    }

    def "a value may contain '='"() {
        expect:
        new IniReader(write('b.grd', GRD)).getStringValue('Data', 'Expression') == 'a=b+c'
    }

    def "CRLF line endings and surrounding whitespace are ignored"() {
        when:
        IniReader ir = new IniReader(write('c.grd', GRD.replace('\n', '\r\n').replace('Columns=4320', '   Columns=4320   ')))

        then:
        ir.getIntegerValue('GeoReference', 'Columns') == 4320
        ir.getStringValue('General', 'Title') == 'bio01'
    }

    def "missing keys, sections and files give the defaults"() {
        when:
        IniReader ir = new IniReader(write('d.grd', GRD))
        IniReader none = new IniReader(new File(tmpDir, 'does-not-exist.grd').path)

        then:
        ir.getStringValue('General', 'Nothing') == ''
        ir.getIntegerValue('Nothing', 'Columns') == 0
        ir.getDoubleValue('General', 'Nothing') == 0d
        !ir.valueExists('General', 'Nothing')
        // keys are per section
        !ir.valueExists('General', 'Columns')
        none.getStringValue('General', 'Title') == ''
    }

    def "values that are not numbers read as 0"() {
        when:
        IniReader ir = new IniReader(write('e.grd', GRD))

        then:
        ir.getIntegerValue('General', 'Title') == 0
        ir.getDoubleValue('Data', 'Units') == 0d
        ir.getIntegerValue('GeoReference', 'MinX') == 0
    }

    def "a section without the closing bracket is still a section"() {
        expect:
        new IniReader(write('f.grd', '[Data\nNoDataValue=-1\n')).getIntegerValue('Data', 'NoDataValue') == -1
    }

    def "values written with setValue and write can be read back"() {
        given:
        IniReader ir = new IniReader(write('g.grd', GRD))
        ir.setValue('Data', 'MinValue', '1.5')
        String out = new File(tmpDir, 'out.grd').path

        when:
        ir.write(out)
        IniReader back = new IniReader(out)

        then:
        back.document == ir.document
        back.getDoubleValue('Data', 'MinValue') == 1.5d
    }

    /**
     * The parser only accepts a section name when ']' is after position 2 and a key when '=' is
     * after position 1, so one character sections are ignored (their keys go to the previous
     * section) and one character keys are stored under an empty key.
     */
    def "one character section names and keys are read"() {
        when:
        IniReader ir = new IniReader(write('h.ini', '[A]\nx=1\n[Bb]\nyy=2\n'))

        then:
        ir.getIntegerValue('A', 'x') == 1
        ir.getIntegerValue('Bb', 'yy') == 2
    }
}
