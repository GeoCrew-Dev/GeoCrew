import json,random
from pyproj import Geod
g=Geod(ellps='GRS80'); random.seed(7)
out={'about':'Worked out with pyproj (GeographicLib) on GRS 80 by test/data/geod.py.','ways':[],'rings':[]}
for lon,lat,span in [(108.7,34.1,0.01),(116,40,1),(121,-33,0.001),(179.99,10,0.05),(-70,65,20),(90,28,5)]:
    for _ in range(4):
        a=[lon+random.uniform(-span,span),lat+random.uniform(-span,span)]; b=[lon+random.uniform(-span,span),lat+random.uniform(-span,span)]
        a[0]=(a[0]+540)%360-180; b[0]=(b[0]+540)%360-180
        az,_,d=g.inv(a[0],a[1],b[0],b[1]); out['ways'].append({'from':a,'to':b,'metres':d,'bearing':az%360})
import math
for lon,lat,r in [(108.7,34.1,0.0005),(108.7,34.1,0.02),(116,40,0.5),(121,-33,0.01),(179.999,10,0.02),(20,70,0.1)]:
    n=7; ring=[[((lon+r*random.uniform(.5,1)*math.cos(2*math.pi*i/n))+540)%360-180,lat+r*random.uniform(.5,1)*math.sin(2*math.pi*i/n)] for i in range(n)]
    A,_=g.polygon_area_perimeter([p[0] for p in ring],[p[1] for p in ring]); out['rings'].append({'ring':ring,'area':abs(A)})
print(json.dumps(out,indent=0))
