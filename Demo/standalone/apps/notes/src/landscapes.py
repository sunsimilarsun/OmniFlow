"""Original vector covers. Deterministic outlines, with no images or network dependencies."""
from random import Random

def gradient(name, colors, horizontal=False):
    stops = ''.join(f'<stop offset="{round(i*100/(len(colors)-1))}%" stop-color="#{c}"/>' for i,c in enumerate(colors))
    direction = 'x2="1" y2="0"' if horizontal else 'x2="0" y2="1"'
    return f'<linearGradient id="{name}" {direction}>{stops}</linearGradient>'

def pine(rng):
    # One cut-paper spruce repeated at different scales to form the forest edges.
    branches = ["M0 0"]
    for sign in (-1, 1):
        if sign == 1:
            branches.append("M0 0")
        for i in range(11):
            y = 9 + i*7
            w = sign * (4 + i*1.6 + rng.randint(-2, 2))
            branches.append(f"L{int(w)} {y+7} {int(w*0.68)} {y+6} {int(w*0.84)} {y+10} {int(w*0.33)} {y+5}")
        branches.append("L0 90Z")
    return '<g id="spruce"><path d="M0 12 1.7 100h-3.4Z' + ''.join(branches) + '"/></g>'

def samples(rng, points, texture, step=6):
    coords = []
    for (x,y),(u,v) in zip(points,points[1:]):
        for k in range(x,u,step):
            f=(k-x)/(u-x)
            coords.append((k,round(y+f*(v-y)+rng.uniform(-texture,texture))))
    coords.append(points[-1])
    return coords

def ridge(rng, points, fill, texture=2, trees=0, step=6):
    coords=samples(rng,points,texture,step)
    line=' '.join(f"{x} {y}" for (x,y) in coords)
    edge=f'M{line} V320 H{coords[0][0]}Z'
    if not trees:
        return f'<path fill="{fill}" d="{edge}"/>'
    # Tiny firs in the middle distance, taller ones toward the viewer.
    canopy=[]
    for (x,y),(u,v) in zip(coords,coords[1:]):
        mid=round((x+u)/2)
        h=round(trees*rng.uniform(.22,1))
        canopy.append(f"M{x} {y+2} {mid} {y-h} {u} {v+2}Z")
    return f'<path fill="{fill}" d="{edge}{"".join(canopy)}"/>'

def tree(x,y,h,color):
    return f'<use href="#spruce" fill="#{color}" transform="translate({x} {y-h}) scale({h/100:g})"/>'

def flecks(rng, start, end, n, c, length=58):
    p=[]
    for _ in range(n):
        x=rng.randint(0,1120)
        y=rng.randint(start,end)
        p.append(f"M{x} {y}h{rng.randint(4,length)}")
    return f'<path d="{"".join(p)}" stroke="#{c}" stroke-width="1.3" opacity=".54"/>'

def artwork():
    rng = Random(728)
    art = [
        gradient("canopy-sky",["e8edd9","f5e9c7","ffdda7"]),
        gradient("mist",["9eb9a4","eff0cd"]),
        gradient("pine-glen",["68927e","a1c19a"]),
        gradient("tarn",["f7e8be","a5c2a8","729e88"]),
        gradient("sea-sky",["a3c9d6","f5dbbf","f9d49c"]),
        gradient("water",["6296aa","366683","163e5c"]),
        gradient("sun",["ec976b","ffcd89"]),
        pine(rng),
        '''<filter id="paper-grain" x="0" y="0" width="100%" height="100%" color-interpolation-filters="sRGB">
          <feTurbulence type="fractalNoise" baseFrequency=".69" numOctaves="3" stitchTiles="stitch"/>
          <feColorMatrix type="matrix" values="0 0 0 0 .22  0 0 0 0 .18  0 0 0 0 .10  .33 .33 .33 0 -.25"/>
        </filter>
        <g id="birds" fill="none" stroke="#34584e" stroke-linecap="round">
          <path stroke-width="2.6" d="M0 3q9 0 14 8 3-10 15-11M36 22q5-2 11 4 3-6 9-8M-29 15q6 0 10 6 2-5 9-7"/>
        </g>
        <symbol id="mountain" viewBox="0 0 1120 300" preserveAspectRatio="xMidYMid slice">
          <rect width="1120" height="305" fill="url(#canopy-sky)"/>
          <circle cx="732" cy="87" r="53" fill="url(#sun)"/>
          <path fill="#fff5d9" opacity=".78" d="M90 57Q181 54 260 43q29-3 78-1l132 6q-115 2-162 10l-218 2ZM537 100q81-6 109-14t71-4l104 5q-59-1-133 6t-151 7ZM810 41q121-12 161-9l121 4q-148 2-282 5"/>
          <use href="#birds" transform="translate(510 47) scale(.81)"/>''',
        ridge(rng,[(0,59),(62,84),(104,62),(140,75),(219,53),(255,73),(285,68),(308,86),(344,94),(415,79),(461,96),(498,85),(543,108),(576,103),(621,119),(678,94),(726,124),(783,101),(835,81),(881,94),(952,59),(987,65),(1050,32),(1120,56)],"url(#mist)",3),
        ridge(rng,[(0,97),(75,119),(113,78),(159,94),(206,108),(233,98),(277,116),(341,128),(399,111),(434,120),(475,116),(523,125),(594,149),(639,131),(657,140),(719,123),(762,129),(843,107),(906,115),(1012,96),(1120,47)],"#91ad90",2),
        '<path fill="#dae1b9" opacity=".6" d="M140 125q177 8 289 7t181 6l150-6q-85 19-268 19t-352-26Z"/>',
        ridge(rng,[(0,15),(59,52),(109,68),(153,97),(205,104),(274,134),(348,139),(385,149),(418,147),(499,164),(573,166),(621,171),(662,182),(735,182)],"url(#pine-glen)",1,6,5),
        ridge(rng,[(497,183),(562,161),(612,160),(687,140),(743,151),(792,137),(843,127),(896,107),(973,89),(1024,88),(1120,40)],"#618c77",1,6,5),
        '<path fill="url(#tarn)" d="M0 176H1120V300H0Z"/>',
        flecks(rng,177,289,115,"fff0c8",55),
        '<path fill="#f9e8b6" d="M651 176h134l-97 6 35 4-88 1 17-4-38-1Zm-16 18h80l-59 3Zm-21 8h31l-45 2 14-2Zm-37 19h67l-42 3Z"/>',
        ridge(rng,[(716,179),(774,168),(813,169),(877,149),(907,154),(947,129),(987,124),(1057,98),(1120,92)],"#387363",1,15,5).replace('V320 H716Z','V189 L716 179Z'),
        ridge(rng,[(0,85),(75,119),(125,127),(165,143),(208,140),(249,170),(310,166),(343,179),(372,175),(449,191),(479,196),(518,203)],"#39745e",1,16,6).replace('V320 H0Z','L0 216Z'),
        '<path fill="#315f50" d="M1120 159Q994 176 934 188T821 207l-132 14 102 5 257 16 72 12Z"/>',
        '<path fill="#e5d6a2" d="M0 192 105 160 188 179 298 189 412 200 344 205 247 201 211 210 124 219 35 218 0 231Z"/>',
    ]
    for x in range(846,1130,13):
        art.append(tree(x,221-int((x-846)*.17),rng.randint(24,84),"275e50"))
    art.extend([
        '<path fill="#2e6655" d="M1120 146 1032 157 949 199 871 212 760 244 715 285 1120 300Z"/>',
        ridge(rng,[(0,103),(59,133),(164,168),(224,206),(291,222),(348,237),(420,241),(477,262),(541,277),(638,301)],"#235545",2,21,8),
        ridge(rng,[(670,308),(735,271),(806,250),(822,223),(879,215),(927,180),(959,181),(998,168),(1025,147),(1120,145)],"#164d46",3,23,8),
        '<path fill="#9eaf6b" d="M0 199Q138 177 221 209T369 245Q557 260 640 300H0Z"/>',
        '<path fill="#7c975c" d="M0 259Q185 204 315 245L460 269 547 305H0Z"/>',
        '<path fill="#ead397" d="M425 300Q473 281 341 266T250 237L279 229Q219 246 346 259T494 300Z"/>',
        '''<g transform="translate(292 215)">
         <path d="M0 16h50V-5L25-19 0-3Z" fill="#f0c884"/><path d="M25-19 50-5v21H27Z" fill="#c9814c"/>
         <path d="m-7-2 15-19h28L59-2H29L15-15 0 0Z" fill="#934931"/>
         <path d="M7 16V2h9v14m18-7V3h8v6M30-20v-7h5v7" fill="#39584a"/>
         <path d="M25-2H58" stroke="#ffb36b" stroke-width="2"/>
        </g>'''
    ])
    for x,y,h in [(189,227,81),(213,219,55),(245,227,32),(354,245,36),(372,249,55),(388,254,33)]:
        art.append(tree(x,y,h,"2b5c43"))
    for x,y,h in [(898,301,155),(864,289,98),(827,295,86),(816,300,65),(973,268,191),
                  (1012,302,250),(944,302,184),(1072,300,315),(107,270,209),(78,277,239),
                  (16,289,287),(148,291,154),(64,272,140),(177,295,105),(224,306,85)]:
        art.append(tree(x,y,h,"113f37"))
    art += [
        ridge(rng,[(0,196),(85,222),(136,252),(199,269),(244,288),(336,303)],"#103b33",3,10,8),
        ridge(rng,[(631,303),(745,279),(798,277),(835,263),(908,250),(994,219),(1120,205)],"#103b33",3,8,8),
        '<rect width="1120" height="300" filter="url(#paper-grain)" opacity=".39"/></symbol>',
        '''<symbol id="sea" viewBox="0 0 1120 300" preserveAspectRatio="xMidYMid slice">
        <rect width="1120" height="310" fill="url(#sea-sky)"/>
        <circle cx="412" cy="90" r="59" fill="#ffe6a6"/>
        <path d="M214 61q59-4 104-14t86-3l127 7-193 3Zm431 18q73-8 89-4l181-7-105-5Q685 65 645 79Z" opacity=".66" fill="#faecd8"/>
        <use href="#birds" transform="translate(623 42) scale(.95)"/>''',
        ridge(rng,[(0,120),(57,112),(174,158),(235,145),(281,152),(325,149),(378,165),(483,176),(639,168),(758,129),(818,141),(926,91),(1120,104)],"#91a7a6",2.5),
        '<path fill="url(#water)" d="M0 169H1120V310H0Z"/>',
        flecks(rng,170,300,189,"bcd2cd",37),
        '<path fill="#ffdda3" d="M337 169h172l-121 7 80 5-169 2 92-5Zm14 22h96l-137 4ZM278 206l147-6-103 6Zm84 11h48l-68 2Zm-23 15h46l-71 3Zm-70 23h100l-39 3Z"/>',
        '<path d="M582 222h62l-15 11h-34Z" fill="#183d4a"/><path d="M614 152v67h-31Z" fill="#fff6dc"/><path d="M619 161v58h23Z" fill="#f8c77f"/>',
        '<path d="M1120 114Q1001 153 935 132L822 151 780 203 678 235l442 32Z" fill="#495969"/>',
        '<path d="M0 69 92 107 123 111 208 175 160 190 212 218 324 249 249 272 395 310H0Z" fill="#274a54"/>',
        '''<g transform="translate(867 67)">
        <path fill="#fff1d2" d="M-17 99-9 0H9L17 99Z"/><path fill="#c0593d" d="M-14 61 13 51 10 29-12 39ZM-12 0v-14L0-25 12-14V0Z"/>
        <path fill="#1c4053" d="M-15 0h30v6h-30Zm1-14L0-27l14 13ZM-2 18h4v10h-4Z"/><path fill="#ffd381" d="M-6-11h12v9H-6Z"/>
        </g>''',
        ridge(rng,[(710,305),(777,226),(828,193),(812,173),(875,150),(969,151),(1012,119),(1120,107)],"#345444",3),
        '<path d="M0 188Q113 173 145 223T302 300H0ZM1120 97 969 154 876 171l-64 59L644 300h476Z" fill="#172f40"/>',
        '<rect width="1120" height="300" filter="url(#paper-grain)" opacity=".42"/></symbol>'
    ]
    return ''.join(art)
