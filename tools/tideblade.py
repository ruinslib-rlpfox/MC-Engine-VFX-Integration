"""生成棱光演示用的原创潮汐剑。长度单位为格，Y 朝上，正面朝 +Z。"""
from collections import OrderedDict
from math import sin, cos, pi, hypot, tau
from pathlib import Path

OUT = Path(__file__).resolve().parents[1] / 'src/main/resources/assets/prismweave/meshes'
PALETTE = dict(ink='13233e', midnight='1b4162', steel='538ba1', silver='bbe5e4',
               brass='ba703d', gold='ffce78', ivory='fff1b5', jade='08a596',
               cyan='3ffadb', pearl='cafff8', tide='199cc7')
parts = OrderedDict()


def part(name):
    global faces
    faces = parts.setdefault(name, [])


def add(color, *pts):
    for k in range(2, len(pts)):
        faces.append((color, (pts[0], pts[k-1], pts[k])))


def gem(x, y, z, w, h, d, colors, sides=4, phase=0):
    ring = [(x + w*cos(phase+i*tau/sides), y+h*sin(phase+i*tau/sides), z) for i in range(sides)]
    for i, p in enumerate(ring):
        for s in (-1, 1):
            a, b = (p, ring[i-1])[::s]
            add(colors[i % len(colors)], b, a, (x, y, z+s*d))


def lathe(rows, n=12):
    for (y, r, color), (v, t, _) in zip(rows, rows[1:]):
        for i in range(n):
            a, b = tau*(i+.5)/n, tau*(i+1.5)/n
            add(color, (r*cos(a), y, r*sin(a)), (t*cos(a), v, t*sin(a)),
                (t*cos(b), v, t*sin(b)), (r*cos(b), y, r*sin(b)))
    for y, r, color in (rows[0], rows[-1]):
        for i in range(n):
            a, b = tau*(i+.5)/n, tau*(i+1.5)/n
            add(color, (0,y,0), (r*cos(a),y,r*sin(a)), (r*cos(b),y,r*sin(b)))


def ribbon(path, z, colors, depth):
    # 沿二维曲线挤出菱形截面，生成凸起的金属线和刃面。
    prev = None
    for i, (x,y,r) in enumerate(path):
        a, b = path[max(0,i-1)], path[min(len(path)-1,i+1)]
        dx, dy = b[0]-a[0], b[1]-a[1]
        scale = r/hypot(dx,dy)
        row = [(x-dy*scale,y+dx*scale,z), (x,y,z+depth*r), (x+dy*scale,y-dx*scale,z), (x,y,z-depth*r)]
        if prev:
            for k in range(4):
                add(colors[k%len(colors)], prev[k-1], prev[k], row[k], row[k-1])
        else:
            add(colors[0], *row)
        prev = row
    add(colors[0], *prev[::-1])


def ring(cx, cy, z, rx, ry, width, colors, n=32):
    for i in range(n):
        def point(j, k):
            a, b = tau*j/n, tau*k/6
            return (cx + (rx+width*cos(b))*cos(a), cy+(ry+width*cos(b))*sin(a), z+width*sin(b))
        for k in range(6):
            add(colors[k%len(colors)], point(i,k), point(i+1,k), point(i+1,k+1), point(i,k+1))


def make():
    parts.clear()
    part('body_grip')
    lathe([(-1.40,.026,'gold'),(-1.34,.082,'midnight'),(-1.27,.055,'brass'),(-1.24,.051,'ink'),
           (-.86,.054,'gold'),(-.83,.075,'midnight'),(-.79,.10,'gold'),(-.74,.087,'gold')])
    gem(0,-1.405,0,.071,.126,.071,['gold','midnight','brass','midnight'])
    part('light_pommel')
    for t in (-1,1):
        gem(0,-1.345,t*.078,.025,.04,.014,['jade','cyan'])
    for i in range(9):
        part(f'detail_wrap_{i}')
        y = -1.236+i*.041
        lathe([(y,.052,'midnight'),(y+.009,.056,'steel'),(y+.016,.056,'midnight'),(y+.037,.052,'midnight')])
    part('body_blade')
    ribbon([(0,-.71,.15),(0,-.46,.185),(0,-.13,.12),(0,1.07,.082),(0,1.53,.002)],0,
           ['steel','midnight','ink','silver'],.45)
    for s in (-1,1):
        part('water_edge')
        ribbon([(s*x,y,r) for x,y,r in [(.13,-.64,.05),(.20,-.27,.09),(.163,.12,.076),
                (.13,.88,.064),(.102,1.15,.066),(.002,1.69,.002)]],0,['tide'],.75)
        part('body_edge')
        ribbon([(s*x,y,r) for x,y,r in [(.146,-.64,.024),(.18,-.33,.025),(.114,.14,.012),(.085,.94,.014),(.002,1.51,.002)]],0,
               ['silver','steel','silver','steel'],2.9)
        part('body_guard')
        ribbon([(s*x,y,r) for x,y,r in [(0,-.717,.107),(.225,-.63,.083),(.403,-.56,.066),(.546,-.42,.05),(.62,-.21,.003)]],0,
               ['gold','ink','ink','gold'],1.15)
        ribbon([(s*x,y,r) for x,y,r in [(.09,-.74,.066),(.27,-.725,.048),(.425,-.68,.042),(.565,-.54,.003)]],0,
               ['steel','midnight','steel','midnight'],1)
        ribbon([(s*x,y,r) for x,y,r in [(.05,-.68,.081),(.238,-.475,.057),(.332,-.196,.002)]],0,['gold','brass'],1.6)
        part('light_wings')
        ribbon([(s*x,y,r) for x,y,r in [(.205,-.58,.011),(.382,-.468,.04),(.499,-.28,.005)]],0,['cyan','jade'],1.1)
        for t in (-1,1):
            part('body_guard')
            ribbon([(s*x,y,r) for x,y,r in [(.02,-.756,.024),(.216,-.66,.018),(.412,-.584,.012),(.536,-.453,.003)]],t*.074,
                   ['ivory','gold'],.55)
            part('light_veins')
            ribbon([(s*x,y,r) for x,y,r in [(.092,-.494,.015),(.046,-.32,.011),(.02,.31,.006),(0,1.04,.001)]],t*.059,['cyan','jade'],.55)
            for j in range(3):
                part(f'detail_filigree_{s}_{t}_{j}')
                x, y = .276+j*.056, -.615+j*.023
                ring(x*s,y,t*.077,.021,.021,.004,['brass','gold','ivory'],16)
                gem(x*s,y,t*.077,.015,.015,.009,['jade','cyan'],8)
    part('body_crown')
    gem(0,-.646,0,.205,.265,.158,['midnight','ink','steel','midnight'])
    for t in (-1,1):
        part('body_crown')
        gem(0,-.657,t*.122,.125,.182,.064,['brass','gold','ivory','gold'])
        part('light_core')
        gem(0,-.657,t*.157,.086,.136,.062,['cyan','jade','cyan','pearl'])
        part(f'detail_crown_{t}')
        ring(0,-.657,t*.132,.183,.183,.012,['brass','gold','ivory'])
        for j in range(12):
            a = j*tau/12
            part(f'detail_stud_{t}_{j}')
            gem(.182*cos(a),-.657+.182*sin(a),t*.149,.013,.013,.011,['gold','ivory'],8)
        for j in range(5):
            y = -.243 + j*.20
            part(f'detail_rune_{t}_{j}')
            w = .05-j*.005
            for s in (-1,1):
                ribbon([(0,y,.008),(s*w,y+.057,.007),(0,y+.122,.002)], t*.076,['gold','ivory'],.6)
            part('light_runes')
            gem(0,y+.052,t*.078,.014,.033,.009,['cyan','pearl'])


def export():
    OUT.mkdir(exist_ok=True, parents=True)
    lines = ['# Prism / Tideglass', 'mtllib tideblade.mtl']
    indices = {}
    for name, faces in parts.items():
        lines.append('o '+name)
        last = None
        for color, tri in faces:
            if color != last:
                lines.append('usemtl '+color)
                last = color
            vertices=[]
            for point in tri:
                p = tuple(round(c,6) for c in point)
                if p not in indices:
                    indices[p]=len(indices)+1
                    lines.extend(['v %.6f %.6f %.6f'%p,'vt %.6f %.6f'%(p[0]*.72+.5,(p[1]+1.55)/3.3)])
                vertices.append('{0}/{0}'.format(indices[p]))
            lines.append('f '+' '.join(vertices))
    (OUT/'tideblade.obj').write_text('\n'.join(lines)+'\n',encoding='utf8')
    with (OUT/'tideblade.mtl').open('w',encoding='utf8') as f:
        for color, rgb in PALETTE.items():
            channels = [int(rgb[i:i+2],16)/255 for i in (0,2,4)]
            f.write(f'newmtl {color}\nKd %.5f %.5f %.5f\nmap_Kd #prism\n\n'%tuple(channels))
    print(len(indices), '个位置，',sum(map(len,parts.values())),'个三角形')


if __name__ == '__main__':
    make()
    export()
